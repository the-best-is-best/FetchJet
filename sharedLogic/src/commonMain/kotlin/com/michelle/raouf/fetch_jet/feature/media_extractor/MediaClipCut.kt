package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.log.AppLog
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.feature.video_cut.VideoCut
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okio.Path
import kotlin.math.roundToLong
import com.tbib.kmp_localization.LocalizationManager
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings

internal const val STEP_CUTTING_CLIP = "Cutting the clip"

private val COPY_FASTSTART = setOf("mp4", "m4v", "mov", "m4a")

internal fun clipTimeMs(text: String?): Long? =
    text?.trim()?.takeIf { it.isNotEmpty() }?.let { parseTimeToSecondsOrNull(it) }
        ?.takeIf { it.isFinite() && it >= 0.0 }?.let { (it * 1000.0).roundToLong() }

internal fun clipSectionArgs(clipStart: String?, clipEnd: String?, clipByCutting: Boolean): List<String> {
    if (clipByCutting || (clipStart.isNullOrBlank() && clipEnd.isNullOrBlank())) return emptyList()
    val s = clipStart?.trim()?.ifBlank { null } ?: "0"
    val e = clipEnd?.trim()?.ifBlank { null } ?: "inf"
    return listOf("--download-sections", "*$s-$e")
}

internal fun sectionFailure(task: DownloadTask): Exception {
    val strings = LocalizationManager.Strings
    val alternative = strings.fullThenCutTitle(VideoCut.isAudioName(task.fileName))
    return Exception("${strings.clipOnlyTitle} — ${strings.videoCutFailed}. ${strings.clipUnavailableHint} $alternative")
}

internal fun validateClipRange(task: DownloadTask) {
    val start = if (task.clipStart.isNullOrBlank()) 0L else clipTimeMs(task.clipStart) ?: throw sectionFailure(task)
    val end = if (task.clipEnd.isNullOrBlank()) null else clipTimeMs(task.clipEnd) ?: throw sectionFailure(task)
    if ((end == null && start == 0L) || (end != null && end <= start)) throw sectionFailure(task)
}

internal fun isClipTask(task: DownloadTask): Boolean =
    !task.clipStart.isNullOrBlank() || !task.clipEnd.isNullOrBlank()

internal suspend fun MediaStreamDownloader.cutClipExactly(
    taskId: String,
    task: DownloadTask,
    file: Path,
    offsetMs: Long,
    sectionDownload: Boolean,
    onTailRepair: ((ClipTailRepair) -> Unit)? = null,
    onNaturalTiming: ((Long) -> Unit)? = null
): Path {
    val startMs = clipTimeMs(task.clipStart) ?: 0L
    val endMs = clipTimeMs(task.clipEnd)
    if (startMs <= 0L && endMs == null) return file
    val name = file.name
    val audio = VideoCut.isAudioName(name)
    val from = (startMs - offsetMs).coerceAtLeast(0L)
    val to = endMs?.let { (it - offsetMs).coerceAtLeast(0L) }
    val input = file.toString()
    if (sectionDownload && !audio) {
        val strings = LocalizationManager.Strings
        reportPostProcess(taskId, strings.stepCheckingFile, -1f)
        if (offsetMs != startMs) throw sectionFailure(task)
        var timing: VideoCut.SectionTiming? = null
        val bounds = inspectSection(taskId, input, startMs, to) { timing = it }
        val difference = timing?.naturalDifferenceMs ?: 0L
        if (bounds == VideoCut.SectionBounds.BOUNDED && difference > 0L && onNaturalTiming != null) {
            onNaturalTiming(difference)
        } else if (bounds != VideoCut.SectionBounds.MATCH) {
            if (bounds == VideoCut.SectionBounds.INVALID && timing == null && to != null && onTailRepair != null) {
                attemptTailRepair(task, file, startMs, to)?.let { repair ->
                    onTailRepair(repair)
                    onNaturalTiming?.invoke(repair.timing.naturalDifferenceMs)
                    reportPostProcess(taskId, "", POST_PROCESS_CLEAR)
                    return repair.output
                }
            }
            val report = timing
            if (report != null && offerOriginalSection(task, file, report)) {
                val step = pauseForSectionChoice(taskId, report, verified = false)
                throw Exception(step)
            }
            updateTaskState(taskId) { it.copy(retainedSection = com.michelle.raouf.fetch_jet.domain.model.RetainedSectionState.UNVERIFIED) }
            throw Exception(strings.clipOriginalUnavailable)
        }
        reportPostProcess(taskId, "", POST_PROCESS_CLEAR)
        return file
    }
    val durationMs = VideoCut.durationMs(input)
    if (!task.clipByCutting && (durationMs <= 0L || (to != null && durationMs + 100L < to))) {
        throw sectionFailure(task)
    }
    if (sectionDownload && audio && (to == null || durationMs <= to + 100L)) return file
    if (from <= 0L && !sectionDownload && (to == null || (durationMs > 0L && to >= durationMs))) return file
    val end = when {
        to == null -> durationMs
        durationMs > 0L -> minOf(to, durationMs)
        else -> to
    }
    if (end - from < VideoCut.MIN_LENGTH_MS) {
        if (sectionDownload) throw sectionFailure(task)
        throw Exception("The clip range is outside the video")
    }
    val base = name.substringBeforeLast('.')
    val parent = file.parent ?: throw sectionFailure(task)
    val ext = runCatching { VideoCut.outputExtension(input, name) }.getOrDefault(name.substringAfterLast('.', "mp4"))
    val out = parent / "$base.fjclip.$ext"
    reportPostProcess(taskId, STEP_CUTTING_CLIP, 0f)
    val ok = try {
        VideoCut.cut(
            input,
            out.toString(),
            from,
            end,
            { reportPostProcess(taskId, STEP_CUTTING_CLIP, it.fraction.coerceIn(0f, 0.99f)) },
            if (to == null) durationMs else 0L
        )
    } catch (e: CancellationException) {
        withContext(NonCancellable) { VideoCut.deleteWhenFree(out.toString()) }
        throw e
    } catch (e: Exception) {
        AppLog.e("clip cut failed: ${e.message}")
        false
    }
    if (ok && AppFileSystem.exists(out)) {
        if (!task.clipByCutting && to != null && kotlin.math.abs(VideoCut.durationMs(out.toString()) - (to - from)) > 100L) {
            runCatching { AppFileSystem.delete(out) }
            throw sectionFailure(task)
        }
        val target = parent / "$base.$ext"
        AppFileSystem.atomicMove(out, target)
        if (file != target) runCatching { AppFileSystem.delete(file) }
        reportPostProcess(taskId, "", POST_PROCESS_CLEAR)
        return target
    }
    runCatching { AppFileSystem.delete(out) }
    if (!task.clipByCutting) throw sectionFailure(task)
    AppLog.e("clip cut: the exact cut failed, using a stream copy")
    return copyCut(taskId, file, from, to) ?: throw Exception("ffmpeg could not cut the clip")
}

private suspend fun MediaStreamDownloader.copyCut(taskId: String, file: Path, fromMs: Long, toMs: Long?): Path? {
    val parent = file.parent ?: return null
    val ext = file.name.substringAfterLast('.', "mp4")
    val out = parent / "${file.name.substringBeforeLast('.')}.fjclip.$ext"
    reportPostProcess(taskId, STEP_CUTTING_CLIP, -1f)
    val args = buildList {
        addAll(listOf("-y", "-nostdin", "-v", "error"))
        if (fromMs > 0L) addAll(listOf("-ss", seconds(fromMs)))
        addAll(listOf("-i", file.toString()))
        if (toMs != null) addAll(listOf("-t", seconds(toMs - fromMs)))
        addAll(listOf("-map", "0", "-c", "copy", "-avoid_negative_ts", "make_zero"))
        if (ext.lowercase() in COPY_FASTSTART) addAll(listOf("-movflags", "+faststart"))
        add(out.toString())
    }
    val ok = try {
        runLocalFfmpeg(args) && (AppFileSystem.metadataOrNull(out)?.size ?: 0L) > 0L
    } catch (e: CancellationException) {
        withContext(NonCancellable) { VideoCut.deleteWhenFree(out.toString()) }
        throw e
    }
    reportPostProcess(taskId, "", POST_PROCESS_CLEAR)
    if (!ok) {
        runCatching { AppFileSystem.delete(out) }
        return null
    }
    runCatching { AppFileSystem.delete(file) }
    AppFileSystem.atomicMove(out, file)
    return file
}

private fun seconds(ms: Long): String {
    val v = ms.coerceAtLeast(0L)
    return "${v / 1000}.${(v % 1000).toString().padStart(3, '0')}"
}
