package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.checkCapacity
import com.michelle.raouf.fetch_jet.core.filesystem.storageAt
import com.michelle.raouf.fetch_jet.feature.http_downloader.localDigest
import com.michelle.raouf.fetch_jet.feature.video_cut.VideoCut
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Path
import kotlin.math.ceil

/** An independently checked, copy-only derivative of a retained ISO video section. */
internal data class ClipTailRepair(val source: Path, val sourceDigest: String, val output: Path,
                                   val outputDigest: String, val timing: VideoCut.SectionTiming)

internal data class ClipPacketReport(val headers: List<String>, val video: List<String>, val audio: List<String>) {
    companion object {
        fun parse(text: String): ClipPacketReport? {
            val headers = mutableListOf<String>()
            val video = mutableListOf<String>()
            val audio = mutableListOf<String>()
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isBlank() || line.startsWith("#software:")) continue
                if (line.startsWith("#")) {
                    headers.add(line)
                    continue
                }
                val fields = line.split(',').map(String::trim)
                if (fields.size < 6 || fields[1].toLongOrNull() == null || fields[2].toLongOrNull() == null ||
                    fields[3].toLongOrNull()?.let { it > 0 } != true ||
                    fields[4].toLongOrNull()?.let { it > 0 } != true ||
                    !fields[5].matches(Regex("[0-9a-fA-F]{64}"))) return null
                when (fields[0]) {
                    "0" -> video.add(fields.joinToString(","))
                    "1" -> audio.add(fields.joinToString(","))
                    else -> return null
                }
            }
            if (video.size < 3 || "#hash: SHA256" !in headers || "#media_type 0: video" !in headers ||
                (audio.isNotEmpty() && "#media_type 1: audio" !in headers)) return null
            return ClipPacketReport(headers, video, audio)
        }
    }

    /** Only a single terminal video packet may be removed; no interior packet or audio can change. */
    fun terminalCutoff(lengthMs: Long): Long? {
        if (lengthMs !in 1..600_000) return null
        val tb = headers.singleOrNull { it.startsWith("#tb 0:") }?.substringAfter(':')?.trim()?.split('/') ?: return null
        val num = tb.getOrNull(0)?.toLongOrNull()?.takeIf { it in 1..1_000_000 } ?: return null
        val den = tb.getOrNull(1)?.toLongOrNull()?.takeIf { it in 1..1_000_000_000 } ?: return null
        val cutoff = ceil(lengthMs * (den / (1000.0 * num))).toLong()
        fun pts(row: String) = row.split(',', limit = 4)[2].toLong()
        if (pts(video.last()) < cutoff || video.dropLast(1).any { pts(it) >= cutoff }) return null
        return cutoff
    }

    fun matchesTrimmed(after: ClipPacketReport, lengthMs: Long): Boolean = terminalCutoff(lengthMs) != null &&
        headers == after.headers && audio == after.audio && video.dropLast(1) == after.video
}

/** Only attempted after the normal strict verifier rejects an ISO Clip Only transfer. */
internal suspend fun repairClipTail(source: Path, output: Path, startMs: Long, lengthMs: Long): ClipTailRepair? {
    if (source.name != output.name || source == output || source.name.substringAfterLast('.').lowercase() != "mp4" ||
        startMs <= 0 || lengthMs !in 1..600_000 || AppFileSystem.exists(output)) return null
    val dir = output.parent ?: return null
    val sourceInfo = AppFileSystem.metadataOrNull(source) ?: return null
    if (!sourceInfo.isRegularFile || sourceInfo.symlinkTarget != null) return null
    val size = sourceInfo.size ?: return null
    if (size !in 1..Long.MAX_VALUE - 32_000_000L) return null
    val beforeFile = dir / "before.sha256"
    val afterFile = dir / "after.sha256"
    if (AppFileSystem.metadataOrNull(beforeFile) != null || AppFileSystem.metadataOrNull(afterFile) != null) return null
    suspend fun report(input: Path, file: Path): ClipPacketReport? {
        if (!runLocalFfmpeg(listOf("-n", "-nostdin", "-v", "error", "-xerror", "-protocol_whitelist", "file",
                "-copyts", "-advanced_editlist", "0", "-i", input.toString(), "-map", "0:v", "-map", "0:a?",
                "-c", "copy", "-hash", "sha256", "-f", "framemd5", file.toString()))) return null
        if ((AppFileSystem.metadataOrNull(file)?.size ?: Long.MAX_VALUE) !in 1..16_777_216) return null
        return ClipPacketReport.parse(AppFileSystem.read(file) { readUtf8() })
    }
    var accepted = false
    return try {
        storageAt(dir)?.checkCapacity(size + 32_000_000L, size, "MP4")
        val digest = localDigest(source)
        val before = report(source, beforeFile) ?: return null
        val cutoff = before.terminalCutoff(lengthMs) ?: return null
        if (!runLocalFfmpeg(listOf("-n", "-nostdin", "-v", "error", "-xerror", "-protocol_whitelist", "file",
                "-copyts", "-advanced_editlist", "0", "-i", source.toString(), "-map", "0:v", "-map", "0:a?",
                "-c", "copy", "-bsf:v", "noise=drop='gte(pts,$cutoff)'", "-avoid_negative_ts", "disabled",
                "-f", "mp4", output.toString()))) return null
        val after = report(output, afterFile) ?: return null
        if (!before.matchesTrimmed(after, lengthMs) || localDigest(source) != digest) return null
        var timing: VideoCut.SectionTiming? = null
        val bounds = VideoCut.sectionBounds(output.toString(), startMs, lengthMs) { timing = it }
        val measured = timing ?: return null
        if (bounds != VideoCut.SectionBounds.MATCH &&
            !(bounds == VideoCut.SectionBounds.BOUNDED && measured.naturalDifferenceMs > 0)) return null
        currentCoroutineContext().ensureActive()
        val proof = ClipTailRepair(source, digest, output, localDigest(output), measured)
        accepted = true
        proof
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }
    finally {
        runCatching { AppFileSystem.delete(beforeFile) }
        runCatching { AppFileSystem.delete(afterFile) }
        if (!accepted) runCatching { AppFileSystem.delete(output) }
    }
}
