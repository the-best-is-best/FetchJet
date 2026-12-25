package com.michelle.raouf.fetch_jet.feature.video_cut

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.util.MediaExtensions
import com.michelle.raouf.fetch_jet.core.util.currentEpochMs
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCompress
import com.michelle.raouf.fetch_jet.feature.media_extractor.ffmpegDemuxerTimeBase
import com.michelle.raouf.fetch_jet.feature.media_extractor.runLocalFfmpeg
import com.michelle.raouf.fetch_jet.feature.media_player.MediaPlayback
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path
import okio.Path.Companion.toPath

enum class VideoCutMode { TIME, TIMELINE }

object TrimEntry {
    fun maxStartSeconds(endMs: Long, minLengthMs: Long): Long = (endMs - minLengthMs).coerceAtLeast(0L) / 1000L

    fun minEndSeconds(startMs: Long, minLengthMs: Long): Long = (startMs + minLengthMs + 999L) / 1000L - 1L

    fun initialSeconds(end: Boolean, startMs: Long, endMs: Long, durationMs: Long, minLengthMs: Long): Long {
        if (!end) return startMs.coerceAtLeast(0L) / 1000L
        return maxOf(endMs / 1000L, minEndSeconds(startMs, minLengthMs) + 1L).coerceAtMost(durationMs / 1000L)
    }

    fun pickedMs(end: Boolean, seconds: Long, currentMs: Long, durationMs: Long): Long = when {
        end && durationMs > 0L && seconds >= durationMs / 1000L -> durationMs
        seconds == currentMs / 1000L -> currentMs
        else -> seconds * 1000L
    }
}

data class CutClip(
    val taskId: String,
    val path: String,
    val name: String,
    val bytes: Long,
    val startMs: Long,
    val endMs: Long
)

data class VideoCutProgress(val fraction: Float, val elapsedMs: Long, val etaMs: Long)

data class VideoEncodePlan(val extension: String, val videoArgs: List<String>, val audioArgs: List<String>)

expect object PlatformVideoCutter {
    fun outputExtension(sourceExtension: String): String?
    suspend fun durationMs(input: String): Long?
    suspend fun cut(
        input: String,
        output: String,
        startMs: Long,
        endMs: Long,
        onProgress: (VideoCutProgress) -> Unit
    ): Boolean?
}

class CutEta(private val startedAtMs: Long = currentEpochMs()) {
    private val samples = ArrayDeque<Pair<Long, Float>>()
    private var smoothedEta = -1.0

    fun update(fraction: Float, nowMs: Long = currentEpochMs()): VideoCutProgress {
        val done = fraction.coerceIn(0f, 1f)
        val elapsed = (nowMs - startedAtMs).coerceAtLeast(0L)
        samples.addLast(nowMs to done)
        while (samples.size > 2 && nowMs - samples.first().first > WINDOW_MS) samples.removeFirst()
        if (done >= 1f) return VideoCutProgress(1f, elapsed, 0L)
        if (done < MIN_FRACTION || elapsed < MIN_ELAPSED_MS) return VideoCutProgress(done, elapsed, -1L)
        val overall = done / elapsed.toDouble()
        val first = samples.first()
        val span = nowMs - first.first
        val recent = if (span >= MIN_WINDOW_MS && done > first.second) (done - first.second) / span.toDouble() else overall
        val rate = (overall + recent) / 2.0
        if (rate <= 0.0) return VideoCutProgress(done, elapsed, if (smoothedEta < 0) -1L else smoothedEta.toLong())
        val raw = (1.0 - done) / rate
        smoothedEta = if (smoothedEta < 0) raw else {
            val ticked = (smoothedEta - (nowMs - lastMs)).coerceAtLeast(0.0)
            ticked + (raw - ticked) * SMOOTHING
        }
        lastMs = nowMs
        return VideoCutProgress(done, elapsed, smoothedEta.toLong().coerceAtLeast(0L))
    }

    private var lastMs = startedAtMs

    private companion object {
        const val WINDOW_MS = 8_000L
        const val MIN_WINDOW_MS = 1_500L
        const val MIN_FRACTION = 0.01f
        const val MIN_ELAPSED_MS = 1_200L
        const val SMOOTHING = 0.25
    }
}

object VideoCut {
    const val MIN_LENGTH_MS = 100L

    private val KEEP_CONTAINER = setOf("mp4", "m4v", "mov", "mkv", "ts")
    private val FASTSTART = setOf("mp4", "m4v", "mov")
    private val H264_ENCODERS = listOf("libx264", "h264_videotoolbox", "mpeg4")
    private val usable = mutableMapOf<String, Boolean>()
    private val probeLock = Mutex()

    fun canCut(task: DownloadTask): Boolean =
        task.status == DownloadStatus.COMPLETED &&
                !task.hidden &&
                task.engineType != EngineType.BITTORRENT &&
                task.postProcessLabel == null &&
                !isClip(task) &&
                (MediaPlayback.isVideoName(task.fileName) || MediaPlayback.isAudioName(task.fileName))

    fun isAudio(task: DownloadTask): Boolean = isAudioName(task.fileName)

    fun isAudioName(name: String): Boolean = MediaExtensions.isAudio(name)

    fun title(audio: Boolean): String = if (audio) LocalizationManager.Strings.audioCutTitle else LocalizationManager.Strings.videoCutTitle

    fun timelineHint(audio: Boolean): String =
        if (audio) LocalizationManager.Strings.audioCutOnTimelineHint else LocalizationManager.Strings.videoCutOnTimelineHint

    fun isClip(task: DownloadTask): Boolean = task.cutFromTaskId.isNotBlank()

    fun sourcePath(task: DownloadTask): String = AudioCompress.sourcePath(task)

    fun clipName(sourceName: String, startMs: Long, endMs: Long, extension: String = ""): String {
        val ext = extension.ifBlank { sourceName.substringAfterLast('.', "mp4") }.trimStart('.')
        val base = (if (sourceName.contains('.')) sourceName.substringBeforeLast('.') else sourceName)
            .map { if (it in UNSAFE || it.code < 32) '_' else it }.joinToString("").trim().ifBlank { "video" }
        return "$base (cut ${nameTime(startMs)} - ${nameTime(endMs)}).$ext"
    }

    private const val UNSAFE = "\\/:*?\"<>|"

    private fun nameTime(ms: Long): String {
        val total = ms.coerceAtLeast(0L)
        val h = total / 3_600_000L
        val m = (total % 3_600_000L) / 60_000L
        val s = (total % 60_000L) / 1000L
        val milli = total % 1000L
        val main = if (h > 0) "$h-${pad(m)}-${pad(s)}" else "$m-${pad(s)}"
        return if (milli == 0L) main else "$main.${milli.toString().padStart(3, '0')}"
    }

    private fun pad(v: Long) = v.toString().padStart(2, '0')

    fun clampRange(startMs: Long, endMs: Long, durationMs: Long): Pair<Long, Long> {
        if (durationMs in 1 until MIN_LENGTH_MS) return 0L to durationMs
        val top = if (durationMs > 0L) durationMs else Long.MAX_VALUE / 4
        val start = startMs.coerceIn(0L, top - MIN_LENGTH_MS)
        val end = endMs.coerceIn(start + MIN_LENGTH_MS, top)
        return start to end
    }

    fun isValidRange(startMs: Long, endMs: Long, durationMs: Long): Boolean =
        startMs >= 0L && endMs - startMs >= MIN_LENGTH_MS && (durationMs <= 0L || endMs <= durationMs)

    fun formatTime(ms: Long): String {
        val total = ms.coerceAtLeast(0L)
        val h = total / 3_600_000L
        val m = (total % 3_600_000L) / 60_000L
        val s = (total % 60_000L) / 1000L
        val milli = total % 1000L
        return "${pad(h)}:${pad(m)}:${pad(s)}.${milli.toString().padStart(3, '0')}"
    }

    fun parseTime(text: String): Long? {
        val clean = text.trim().replace(',', '.')
        if (clean.isEmpty()) return null
        val parts = clean.split(':')
        if (parts.size > 3) return null
        val secondsPart = parts.last()
        val whole = secondsPart.substringBefore('.')
        val fraction = secondsPart.substringAfter('.', "")
        if (fraction.length > 3 || fraction.any { !it.isDigit() }) return null
        val seconds = (if (whole.isEmpty()) 0L else whole.toLongOrNull()) ?: return null
        val milli = if (fraction.isEmpty()) 0L else fraction.padEnd(3, '0').toLong()
        val upper = parts.dropLast(1).map { it.toLongOrNull() ?: return null }
        val minutes = upper.lastOrNull() ?: 0L
        val hours = if (upper.size == 2) upper[0] else 0L
        if (seconds < 0 || minutes < 0 || hours < 0) return null
        if (parts.size > 1 && seconds >= 60) return null
        if (parts.size > 2 && minutes >= 60) return null
        return ((hours * 60 + minutes) * 60 + seconds) * 1000L + milli
    }

    fun rangeMessage(startMs: Long, endMs: Long, durationMs: Long): String? {
        val strings = LocalizationManager.Strings
        val full = formatTime(durationMs)
        return when {
            endMs - startMs < MIN_LENGTH_MS -> strings.clipStartAfterEnd(formatTime(startMs), formatTime(endMs))
            durationMs > 0L && startMs >= durationMs -> strings.clipStartExceedsVideo(full)
            durationMs > 0L && endMs > durationMs -> strings.clipEndExceedsVideo(formatTime(endMs), full)
            else -> null
        }
    }

    fun clipsOf(sourceTaskId: String, tasks: List<DownloadTask>): List<CutClip> =
        tasks.filter { it.cutFromTaskId == sourceTaskId }
            .sortedBy { it.createdAtEpochMs }
            .map { clip ->
                val path = sourcePath(clip)
                val size = runCatching { AppFileSystem.metadataOrNull(path.toPath())?.size }.getOrNull()
                CutClip(clip.id, path, clip.fileName, size ?: clip.totalBytes, clip.cutStartMs, clip.cutEndMs)
            }

    fun clipTask(
        id: String,
        source: DownloadTask,
        outputPath: String,
        startMs: Long,
        endMs: Long,
        bytes: Long
    ): DownloadTask = DownloadTask(
        id = id,
        url = "",
        fileName = outputPath.toPath().name,
        destinationPath = source.destinationPath,
        engineType = EngineType.HTTP_DIRECT,
        status = DownloadStatus.COMPLETED,
        totalBytes = bytes,
        downloadedBytes = bytes,
        progress = 1f,
        createdAtEpochMs = currentEpochMs(),
        cutFromTaskId = source.id,
        cutStartMs = startMs,
        cutEndMs = endMs
    )

    suspend fun durationMs(input: String): Long {
        val audio = isAudioName(input)
        if (!audio) PlatformVideoCutter.durationMs(input)?.takeIf { it > 0L }?.let { return it }
        val stream = if (audio) "0:a:0" else "0:v:0"
        val frames = if (audio) listOf("-frames:a", "16") else listOf("-frames:v", "16")
        val head = packetSpan(listOf("-copyts", "-i", input, "-map", stream, "-c", "copy") + frames)
        val tail = packetSpan(listOf("-sseof", "-5", "-copyts", "-i", input, "-map", stream, "-c", "copy"))
        if (head != null && tail != null && tail.second > head.first) return tail.second - head.first
        return streamCopyMs(input, audio)
    }

    internal enum class SectionBounds { MATCH, BOUNDED, INVALID }

    internal data class SectionTiming(
        val videoMs: Long, val audioMs: Long?, val firstMs: Long, val frames: Long, val trimFrames: Long?,
        val audioStartMs: Long = 0L, val naturalDifferenceMs: Long = 0L
    ) {
        fun description(): String = "V ${videoMs} ms" + (audioMs?.let { " · A $it ms" } ?: "") +
            " · Δ $firstMs ms" + if (audioStartMs > 0L) " · A Δ +$audioStartMs ms" else ""
    }

    internal suspend fun sectionBounds(
        input: String, startMs: Long, lengthMs: Long?,
        onMissingStart: () -> Unit = {}, measured: (SectionTiming) -> Unit = {}
    ): SectionBounds {
        val ext = input.substringAfterLast('.').lowercase()
        val iso = ext in setOf("mp4", "m4v", "mov")
        if ((!iso && ext !in setOf("mkv", "webm")) || startMs < 0 ||
            (lengthMs != null && (lengthMs <= 0 || lengthMs > Long.MAX_VALUE - startMs))) return SectionBounds.INVALID
        val report = (progressFile().toString() + ".framecrc").toPath()
        return try {
            val ok = runLocalFfmpeg(listOf(
                "-y", "-nostdin", "-v", "error", "-xerror", "-copyts", "-i", input,
                "-map", "0:v", "-map", "0:a?", "-fps_mode:v", "passthrough", "-enc_time_base:v", ffmpegDemuxerTimeBase,
                "-c:v", "wrapped_avframe", "-c:a", "pcm_s16le", "-f", "framecrc", report.toString()
            ))
            if (!ok) return SectionBounds.INVALID
            val context = kotlinx.coroutines.currentCoroutineContext()
            val head = packetReport(buildList {
                add("-copyts")
                if (iso) addAll(listOf("-advanced_editlist", "0"))
                addAll(listOf("-i", input, "-map", "0:v", "-map", "0:a?", "-t", "1", "-c", "copy"))
            }) ?: return SectionBounds.INVALID
            val tracks = mutableMapOf<Int, ClipTimeline>()
            AppFileSystem.read(report) {
                while (true) {
                    context.ensureActive()
                    val line = readUtf8Line() ?: break
                    if (line.startsWith("#tb ")) {
                        val id = line.substringAfter("#tb ").substringBefore(':').toInt()
                        val base = line.substringAfter(':').trim()
                        val num = base.substringBefore('/').toLong()
                        val den = base.substringAfter('/').toLong()
                        require(num > 0 && den > 0 && id !in tracks)
                        tracks[id] = ClipTimeline(num, den)
                    } else if (line.startsWith("#media_type ")) {
                        val id = line.substringAfter("#media_type ").substringBefore(':').toInt()
                        val track = tracks.getValue(id)
                        track.type = line.substringAfter(':').trim()
                        track.allowMsQuantization = !iso && track.type == "video" && track.num == 1L && track.den == 1000L
                        if (track.type == "audio") track.readAudioHeader(head, id, startMs)
                    } else if (!line.startsWith("#") && line.isNotBlank()) {
                        val fields = line.split(',', limit = 5)
                        val track = tracks.getValue(fields[0].trim().toInt())
                        val pts = fields[2].trim().toLong()
                        val duration = fields[3].trim().toLong()
                        if (track.allowMsQuantization && track.frameCount == 0L && duration in 1L..100L && pts > 100L) {
                            onMissingStart()
                            return@read
                        }
                        require(track.advance(pts, duration))
                    }
                }
            }
            val video = tracks.getValue(0)
            val audio = tracks.filterKeys { it != 0 }.values
            if (video.type != "video" || audio.any { it.type != "audio" || !it.audioMatches(lengthMs, true) }) {
                return SectionBounds.INVALID
            }
            val timeBase = head.lineSequence().firstOrNull { it.startsWith("#tb 0:") }?.substringAfter(':')?.trim()
            if (timeBase != "${video.num}/${video.den}") return SectionBounds.INVALID
            val first = head.lineSequence().filter { it.startsWith("0,") }
                .mapNotNull { it.split(',', limit = 4)[2].trim().toLongOrNull() }.filter { it >= 0L }.minOrNull()
                ?: return SectionBounds.INVALID
            val bounds = video.videoBounds(startMs, lengthMs, first, iso)
            val trimFrames = if (iso && audio.size <= 1 && bounds == SectionBounds.INVALID) {
                video.localTrimFrames(startMs, lengthMs, first)
            } else null
            val naturalDifference = naturalSectionDifferenceMs(bounds, lengthMs, first, iso, audio.singleOrNull())
            if (bounds != SectionBounds.INVALID || trimFrames != null) {
                measured(SectionTiming(video.durationMs, audio.maxOfOrNull { it.durationMs },
                    video.millis(first), video.frameCount, trimFrames, audio.maxOfOrNull { it.audioStartMs } ?: 0L,
                    naturalDifference))
            }
            if (bounds == SectionBounds.MATCH && audio.any { !it.audioMatches(lengthMs) }) {
                SectionBounds.BOUNDED
            } else bounds
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            SectionBounds.INVALID
        } finally {
            runCatching { AppFileSystem.delete(report) }
        }
    }

    internal fun naturalSectionDifferenceMs(
        bounds: SectionBounds, lengthMs: Long?, first: Long, iso: Boolean, audio: ClipTimeline?
    ): Long = if (bounds == SectionBounds.MATCH && lengthMs != null && (iso || first == 0L)) {
        audio?.naturalAudioDifferenceMs(lengthMs) ?: 0L
    } else 0L

    internal class ClipTimeline(val num: Long, val den: Long) {
        var type = ""
        var allowMsQuantization = false
        private var end = 0L
        private var lastDuration = 0L
        private var cadence = 0L
        private var count = 0L
        private var regular = true
        private var longest = 0L
        private var minFrameMs = 0.0
        private var maxFrameMs = Double.POSITIVE_INFINITY
        private var minInterior = Long.MAX_VALUE
        private var maxInterior = 0L
        private var different = 0L
        private var webmOpusStarts = LongRange.EMPTY
        var audioStartMs = 0L
            private set
        private var opusFirstEnd = 0L
        private var opusContainerMs = false
        private var aacPrimingEnd = 0L
        private var primed = false
        private var aac = false
        private var codecPacket = 0L
        private var aacFirstSamples = 0L
        private var roundedOpusStart = false

        fun readAudioHeader(head: String, id: Int, startMs: Long) {
            if (num != 1L) return
            val tbLine = head.lineSequence().firstOrNull { it.startsWith("#tb $id:") }?.substringAfter(':')?.trim()
                ?: return
            val headNum = tbLine.substringBefore('/').toLongOrNull() ?: return
            val headDen = tbLine.substringAfter('/', "").toLongOrNull() ?: return
            if (headNum != 1L || headDen <= 0L) return
            val codec = head.lineSequence().firstOrNull { it.startsWith("#codec_id $id:") }?.substringAfter(':')?.trim()
            val sameTb = headDen == den
            val msTb = headDen == 1000L
            aac = codec == "aac" && den in setOf(44100L, 48000L)
            val packets = head.lineSequence().filter { it.startsWith("$id,") }.take(3).map {
                val fields = it.split(',', limit = 5)
                val p = fields.getOrNull(2)?.trim()?.toLongOrNull() ?: return@map null
                val d = fields.getOrNull(3)?.trim()?.toLongOrNull() ?: return@map null
                p to d
            }.toList()
            val (start, duration) = packets.firstOrNull() ?: return
            val second = packets.getOrNull(1) ?: return
            if (start == 0L && sameTb && second == (duration to duration)) {
                if (aac && duration == 1024L || codec == "opus" && den == 48000L && duration == 960L) codecPacket = duration
            }
            if (aac && sameTb && start in -1024L..-1L && duration == 1024L &&
                second == (start + 1024L to 1024L) && packets.getOrNull(2) == (start + 2048L to 1024L)
            ) {
                aacFirstSamples = if (start == -1024L) 1024L else start + 1024L
            }
            // New FFmpeg muxers can round the first WebM Opus header to 14 ms.
            // Accept that extra millisecond only with three contiguous 20 ms
            // packets; the decoded 648-sample first packet must still prove
            // the 312-sample Opus pre-skip and half-ms rounding interval.
            if (msTb && codec == "opus" && den == 48000L && start == 14L &&
                duration == 20L && second == (34L to 20L) && packets.getOrNull(2) == (54L to 20L)) {
                webmOpusStarts = 960L..1008L
                roundedOpusStart = startMs == 0L
            }
            if (msTb && codec == "opus" && den == 48000L && start in -6L..13L && duration == 20L) {
                val nominal = start * 48L + 312L
                if (second == (start + duration to 20L)) {
                    webmOpusStarts = (nominal - 24L)..(nominal + 24L)
                } else if (second == (start + duration + 1L to 20L) &&
                    packets.getOrNull(2) == (second.first + 20L to 20L)) {
                    val fromSecond = second.first * 48L - 648L
                    webmOpusStarts = (fromSecond - 24L)..(nominal + 24L)
                    roundedOpusStart = startMs == 0L && start == 0L
                }
            }
            if (startMs != 0L) return
            if (codec == "opus" && den == 48000L) {
                if (sameTb && start == 0L && duration in 960L..1008L && second == (duration to 960L)) {
                    opusFirstEnd = duration
                    opusContainerMs = false
                } else if (msTb && start == 0L && duration in 20L..21L && second.first == duration && second.second == 20L) {
                    opusFirstEnd = duration * 48L
                    opusContainerMs = true
                }
            } else if (aac) {
                if (sameTb && start == 0L && duration in 1024L..2048L && second == (duration to 1024L)) {
                    aacPrimingEnd = duration
                } else if (msTb && start == 0L && duration in 21L..47L && second.first == duration && second.second in 21L..24L) {
                    aacPrimingEnd = 1024L
                }
            }
        }

        fun advance(pts: Long, duration: Long): Boolean {
            if (pts < 0L || duration <= 0L || duration > Long.MAX_VALUE - pts) return false
            if (count == 0L && opusFirstEnd != 0L && pts == 312L && duration == 648L) {
                primed = true
            } else if (count == 0L && pts in webmOpusStarts && pts in 1L..1008L && duration == 648L) {
                audioStartMs = millis(pts)
                if (roundedOpusStart) codecPacket = 960L
            } else if (primed && count == 1L && opusFirstEnd != 0L) {
                val ok = if (opusContainerMs) {
                    pts in 960L..opusFirstEnd && duration == 960L
                } else {
                    pts == opusFirstEnd && duration == 960L
                }
                if (!ok) return false
            } else if (count == 0L && aacPrimingEnd != 0L && pts in 1L..2048L && pts + duration in setOf(1024L, 2048L)) {
                primed = true
            } else if (primed && count == 1L && aacPrimingEnd != 0L) {
                if (pts != end) return false
            } else if (allowMsQuantization && count > 0L &&
                (pts == end + 1L || (pts == end - 1L && lastDuration > 1L))) {
                // Millisecond Matroska timestamps and rounded durations can disagree
                // by one tick in either direction. Use the actual next PTS to measure
                // the preceding frame, preserving strictly increasing timestamps.
                lastDuration += pts - end
                regular = false
                different++
            } else if (pts != end) return false
            if (count == 0L && pts == 0L && duration == aacFirstSamples) {
                codecPacket = 1024L
            } else if (codecPacket != 0L && duration != codecPacket && !(count == 0L && roundedOpusStart && duration == 648L)) {
                codecPacket = 0L
            }
            if (count == 0L) {
                cadence = duration
            } else {
                minInterior = minOf(minInterior, lastDuration)
                maxInterior = maxOf(maxInterior, lastDuration)
                if (lastDuration != cadence) {
                    regular = false
                    different++
                }
            }
            if (count > 0 && num == 1L && den == 1000L) {
                minFrameMs = maxOf(minFrameMs, (pts - 1.0) / count)
                maxFrameMs = minOf(maxFrameMs, (pts + 1.0) / count)
            }
            lastDuration = duration
            longest = maxOf(longest, duration)
            count++
            end = pts + duration
            return true
        }

        fun audioMatches(lengthMs: Long?, bounded: Boolean = false): Boolean {
            if (count == 0L || num != 1L || (primed && count < 2L)) return false
            if (audioStartMs > 0L && (!bounded || count < 2L)) return false
            if (lengthMs == null) return true
            val target = lengthMs * (den / 1000.0)
            val tolerance = maxOf(1.0, den / 1000.0)
            val allowance = when {
                !bounded -> tolerance
                aac && lastDuration == 1024L -> 1024.0
                else -> den / 50.0
            }
            return end - lastDuration < target && end >= target - tolerance && end - target <= allowance
        }

        fun naturalAudioDifferenceMs(lengthMs: Long): Long {
            if (codecPacket == 0L || primed || count < 2L || !audioMatches(lengthMs, true) || audioMatches(lengthMs)) return 0L
            val overhang = end - lengthMs * (den / 1000.0)
            if (overhang < 0.0 || overhang >= codecPacket) return 0L
            return maxOf(audioStartMs, durationMs - lengthMs)
        }

        val durationMs get() = millis(end)
        val frameCount get() = count
        fun millis(ticks: Long) = kotlin.math.round(ticks * 1000.0 * num / den).toLong()

        private fun frame(ms: Long) = kotlin.math.ceil(ms * (den / (1000.0 * num)) / cadence - 1e-9).toLong()

        fun localTrimFrames(startMs: Long, lengthMs: Long?, first: Long): Long? {
            if (!regular || count < 2 || lengthMs == null || lengthMs < MIN_LENGTH_MS || first !in 0 until cadence) return null
            val ticksPerMs = den / (1000.0 * num)
            val phase = frame(startMs) * cadence.toDouble() - startMs * ticksPerMs
            if (cadence > ticksPerMs * 100.0 || kotlin.math.abs(phase - first) > 1.0) return null
            val expected = frame(startMs + lengthMs) - frame(startMs)
            if (expected < 2 || count - expected !in 1L..16L || kotlin.math.abs(expected - frame(lengthMs)) > 1L) return null
            val rounding = maxOf(1.0, ticksPerMs)
            val validLast = kotlin.math.abs(lastDuration - cadence - first) <= rounding ||
                kotlin.math.abs(lastDuration - cadence) <= rounding
            if (!validLast) return null
            return expected
        }

        fun videoBounds(startMs: Long, lengthMs: Long?, first: Long, iso: Boolean = true): SectionBounds {
            if (count < 2L || first !in 0 until cadence) return SectionBounds.INVALID
            val ticksPerMs = den / (1000.0 * num)
            val rounding = maxOf(1.0, ticksPerMs)
            if (!regular) {
                val msQuantizedCfr = !iso && num == 1L && den == 1000L &&
                    minInterior > 0L && maxInterior <= 100L && maxInterior - minInterior <= 1L &&
                    lastDuration in 1L..maxInterior + 1L
                if (msQuantizedCfr && lengthMs != null) {
                    val target = lengthMs * ticksPerMs
                    val last = end - lastDuration
                    val inRange = last + first < target && end >= target - rounding && end - target < maxInterior + rounding
                    if (!inRange) return SectionBounds.INVALID
                    val matchesCadence = listOf(24, 25, 30, 48, 50, 60, 90, 100, 120).any { fps ->
                        listOf(1000.0, 1001.0).any { scale ->
                            val frameMs = scale / fps
                            frameMs in minFrameMs..maxFrameMs && count == kotlin.math.ceil(target / frameMs - 1e-9).toLong()
                        }
                    }
                    return if (matchesCadence && startMs == 0L && first == 0L) SectionBounds.MATCH else SectionBounds.BOUNDED
                }
                if (lengthMs == null || different < 2 || longest > ticksPerMs * 100.0) return SectionBounds.INVALID
                val target = lengthMs * ticksPerMs
                return if (end - lastDuration + first < target && end >= target &&
                    end - target < lastDuration) SectionBounds.BOUNDED else SectionBounds.INVALID
            }
            if (cadence > ticksPerMs * 100.0) return SectionBounds.INVALID
            val normalLast = kotlin.math.abs(lastDuration - cadence) <= rounding
            val shiftedLast = kotlin.math.abs(lastDuration - cadence - first) <= rounding
            val clampedLast = lengthMs != null && lastDuration in 1L..cadence &&
                kotlin.math.abs(end - lengthMs * ticksPerMs) <= rounding
            if (!normalLast && !shiftedLast && !clampedLast) {
                return SectionBounds.INVALID
            }
            val startFrame = frame(startMs)
            val phase = startFrame * cadence.toDouble() - startMs * ticksPerMs
            if (lengthMs != null) {
                val target = lengthMs * ticksPerMs
                val last = end - lastDuration
                // Recent FFmpeg versions may report an edit-listed MP4's decoded end
                // normalized to zero, without extending the last frame by its packet phase.
                // Accept that representation only when the packet phase, complete frame count,
                // and exact shifted end all agree; a missing frame still fails below.
                val normalizedIsoEnd = iso && normalLast && first > 0L &&
                    kotlin.math.abs(phase - first) <= 1.0 &&
                    end.toDouble() + first >= target - rounding &&
                    end.toDouble() + first - target < cadence + rounding
                if (frame(startMs + lengthMs) - startFrame != count || last + first >= target ||
                    last + first + cadence < target - 1.0 || (end < target - rounding && !normalizedIsoEnd) ||
                    end - target >= cadence + rounding) return SectionBounds.INVALID
            }
            val exactPhase = kotlin.math.abs(phase - first) <= 1.0
            if (!iso && startMs > 0L) return SectionBounds.BOUNDED
            return if (exactPhase) SectionBounds.MATCH else SectionBounds.BOUNDED
        }
    }

    private suspend fun packetSpan(args: List<String>): Pair<Long, Long>? =
        packetReport(args)?.let { packetSpanOf(it) }

    internal suspend fun clipCodecs(input: String, demuxer: String): List<String> {
        val report = packetReport(listOf(
            "-protocol_whitelist", "file", "-f", demuxer, "-i", input, "-map", "0:v", "-map", "0:a?",
            "-t", "1", "-c", "copy"
        )) ?: return emptyList()
        return report.lineSequence().filter { it.startsWith("#codec_id ") }.map { it.substringAfter(':').trim() }.toList()
    }

    private suspend fun packetReport(args: List<String>): String? {
        val file = progressFile().toString() + ".framemd5"
        return try {
            if (!runLocalFfmpeg(listOf("-y", "-nostdin", "-v", "error") + args + listOf("-f", "framemd5", file))) return null
            runCatching { AppFileSystem.read(file.toPath()) { readUtf8() } }.getOrNull()
        } finally {
            runCatching { AppFileSystem.delete(file.toPath()) }
        }
    }

    fun packetSpanOf(framemd5: String): Pair<Long, Long>? = packetSpanOf(framemd5, 0)

    private fun packetSpanOf(framemd5: String, stream: Int): Pair<Long, Long>? {
        val base = framemd5.lineSequence().firstOrNull { it.startsWith("#tb $stream:") }
            ?.substringAfter(':')?.trim()?.split('/') ?: return null
        val num = base.getOrNull(0)?.trim()?.toLongOrNull() ?: return null
        val den = base.getOrNull(1)?.trim()?.toLongOrNull()?.takeIf { it > 0L } ?: return null
        var first = Long.MAX_VALUE
        var end = Long.MIN_VALUE
        framemd5.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
            val cells = line.split(',').map { it.trim() }
            if (cells.getOrNull(0) != stream.toString()) return@forEach
            val pts = cells.getOrNull(2)?.toLongOrNull() ?: return@forEach
            val duration = cells.getOrNull(3)?.toLongOrNull() ?: 0L
            first = minOf(first, pts)
            end = maxOf(end, pts + duration)
        }
        if (first == Long.MAX_VALUE) return null
        return first * 1000L * num / den to end * 1000L * num / den
    }

    private suspend fun streamCopyMs(input: String, audio: Boolean = false): Long {
        val progress = progressFile()
        val ok = runLocalFfmpeg(
            listOf(
                "-y", "-nostdin", "-v", "error", "-progress", progress.toString(),
                "-i", input, "-map", if (audio) "0:a:0" else "0:v:0", "-map", "0:a:0?", "-c", "copy", "-f", "null", "-"
            )
        )
        val reached = readOutTimeMs(progress)
        runCatching { AppFileSystem.delete(progress) }
        return if (ok) reached else 0L
    }

    suspend fun outputExtension(input: String, sourceName: String): String {
        val ext = sourceName.substringAfterLast('.', "").lowercase()
        if (isAudioName(sourceName)) return ext.ifEmpty { "m4a" }
        PlatformVideoCutter.outputExtension(ext)?.let { return it }
        return encodePlan(input, ext)?.extension ?: "mp4"
    }

    suspend fun encodePlan(input: String, sourceExtension: String): VideoEncodePlan? {
        val ext = sourceExtension.lowercase()
        if (ext == "webm" && works(input, "libvpx-vp9")) {
            return VideoEncodePlan(
                "webm",
                listOf("-c:v", "libvpx-vp9", "-crf", "28", "-b:v", "0", "-deadline", "good", "-cpu-used", "3", "-row-mt", "1"),
                listOf("-c:a", "libopus", "-b:a", "160k")
            )
        }
        val target = if (ext in KEEP_CONTAINER) ext else "mp4"
        val encoder = H264_ENCODERS.firstOrNull { works(input, it) } ?: return null
        val video = when (encoder) {
            "libx264" -> listOf("-c:v", "libx264", "-preset", "medium", "-crf", "18", "-pix_fmt", "yuv420p")
            "h264_videotoolbox" -> listOf("-c:v", "h264_videotoolbox", "-b:v", "${sourceBitrateKbps(input)}k", "-pix_fmt", "yuv420p")
            else -> listOf("-c:v", "mpeg4", "-q:v", "2")
        }
        return VideoEncodePlan(target, video, listOf("-c:a", "aac", "-b:a", "192k"))
    }

    private suspend fun sourceBitrateKbps(input: String): Long {
        val bytes = runCatching { AppFileSystem.metadataOrNull(input.toPath())?.size }.getOrNull() ?: 0L
        val duration = durationMs(input)
        if (bytes <= 0L || duration <= 0L) return 8000L
        return (bytes * 8L / duration).coerceIn(1500L, 80_000L)
    }

    private suspend fun works(input: String, encoder: String): Boolean = probeLock.withLock {
        usable[encoder]?.let { return@withLock it }
        val ok = runCatching {
            runLocalFfmpeg(
                listOf(
                    "-y", "-nostdin", "-v", "error", "-t", "0.5", "-i", input,
                    "-map", "0:v:0", "-frames:v", "2", "-c:v", encoder, "-f", "null", "-"
                )
            )
        }.getOrDefault(false)
        if (ok) usable[encoder] = true
        ok
    }

    suspend fun cut(
        input: String,
        output: String,
        startMs: Long,
        endMs: Long,
        onProgress: (VideoCutProgress) -> Unit,
        sourceDurationMs: Long = 0L
    ): Boolean {
        if (startMs < 0L || endMs - startMs < MIN_LENGTH_MS) return false
        if (isAudioName(output)) return cutAudio(input, output, startMs, endMs, onProgress, sourceDurationMs)
        PlatformVideoCutter.cut(input, output, startMs, endMs, onProgress)?.let { return it }
        val ext = output.substringAfterLast('.', "").lowercase()
        val plan = encodePlan(input, ext)?.takeIf { it.extension == ext } ?: return false
        val toEnd = sourceDurationMs > 0L && endMs >= sourceDurationMs
        val lengthMs = (if (toEnd) sourceDurationMs else endMs) - startMs
        return coroutineScope {
            val progress = progressFile()
            val partial = output.substringBeforeLast('.') + ".part.$ext"
            val args = buildList {
                addAll(listOf("-y", "-nostdin", "-v", "error", "-progress", progress.toString()))
                if (startMs > 0L) addAll(listOf("-ss", seconds(startMs)))
                addAll(listOf("-accurate_seek", "-i", input))
                if (!toEnd) addAll(listOf("-t", seconds(endMs - startMs - 1L)))
                addAll(listOf("-map", "0:v:0", "-map", "0:a:0?", "-sn", "-dn", "-map_metadata", "0", "-map_chapters", "-1"))
                addAll(listOf("-vf", "setpts=PTS-STARTPTS", "-af", "asetpts=PTS-STARTPTS"))
                addAll(plan.videoArgs)
                addAll(plan.audioArgs)
                if (ext in FASTSTART) addAll(listOf("-movflags", "+faststart"))
                add(partial)
            }
            val eta = CutEta()
            onProgress(eta.update(0f))
            val watcher = launch {
                while (isActive) {
                    delay(400)
                    val reached = readOutTimeMs(progress)
                    onProgress(eta.update(if (lengthMs > 0L) reached.toFloat() / lengthMs else 0f))
                }
            }
            var ok = false
            try {
                ok = runLocalFfmpeg(args, CUT_TIMEOUT_MS)
                val made = partial.toPath()
                ok = ok && (AppFileSystem.metadataOrNull(made)?.size ?: 0L) > 0L &&
                        runCatching { AppFileSystem.atomicMove(made, output.toPath()) }.isSuccess
                if (ok) onProgress(eta.update(1f))
                ok
            } finally {
                watcher.cancel()
                runCatching { AppFileSystem.delete(progress) }
                if (!ok) withContext(NonCancellable) { deleteWhenFree(partial) }
            }
        }
    }

    private val AUDIO_ENCODE = mapOf(
        "mp3" to listOf("-c:a", "libmp3lame", "-q:a", "2"),
        "m4a" to listOf("-c:a", "aac", "-b:a", "192k"),
        "aac" to listOf("-c:a", "aac", "-b:a", "192k"),
        "opus" to listOf("-c:a", "libopus", "-b:a", "160k"),
        "ogg" to listOf("-c:a", "libvorbis", "-q:a", "6"),
        "oga" to listOf("-c:a", "libvorbis", "-q:a", "6"),
        "weba" to listOf("-c:a", "libopus", "-b:a", "160k"),
        "flac" to listOf("-c:a", "flac"),
        "wav" to listOf("-c:a", "pcm_s16le"),
        "mka" to listOf("-c:a", "libopus", "-b:a", "160k")
    )

    private val AUDIO_ENCODE_BUILT_IN = mapOf(
        "ogg" to listOf("-c:a", "vorbis", "-strict", "-2", "-ac", "2", "-q:a", "6"),
        "oga" to listOf("-c:a", "vorbis", "-strict", "-2", "-ac", "2", "-q:a", "6")
    )

    private val AUDIO_FORMAT = mapOf("m4a" to "ipod", "aac" to "adts", "weba" to "webm", "oga" to "ogg", "opus" to "ogg", "mka" to "matroska")

    private suspend fun wavPcmCodec(input: String): String? {
        val report = packetReport(listOf(
            "-protocol_whitelist", "file", "-i", input, "-map", "0:a:0",
            "-frames:a", "1", "-c", "copy"
        )) ?: return null
        val codec = report.lineSequence().firstOrNull { it.startsWith("#codec_id 0:") }
            ?.substringAfter(':')?.trim()
        return codec?.takeIf {
            it in setOf("pcm_u8", "pcm_s16le", "pcm_s24le", "pcm_s32le", "pcm_s64le", "pcm_f32le", "pcm_f64le")
        }
    }

    private suspend fun cutAudio(
        input: String,
        output: String,
        startMs: Long,
        endMs: Long,
        onProgress: (VideoCutProgress) -> Unit,
        sourceDurationMs: Long
    ): Boolean {
        val ext = output.substringAfterLast('.', "").lowercase()
        val toEnd = sourceDurationMs > 0L && endMs >= sourceDurationMs
        val lengthMs = (if (toEnd) sourceDurationMs else endMs) - startMs
        val eta = CutEta()
        onProgress(eta.update(0f))
        val copy = listOf("-c:a", "copy")
        val encode = AUDIO_ENCODE[ext]?.let { matchBitrate(it, input, sourceDurationMs) }
        // PCM has no lossy encoding: trimming decoded samples with the exact
        // original codec preserves bit depth and samples, unlike packet copy
        // which may skip up to an entire packet at the requested start.
        val pcm = if (ext == "wav" && startMs > 0L) wavPcmCodec(input) else null
        val order = if (pcm != null) {
            listOf(listOf("-c:a", pcm))
        } else {
            (if (ext == "mp3" && startMs > 0L && encode != null) listOf(encode, copy) else listOfNotNull(copy, encode)) +
                    listOfNotNull(AUDIO_ENCODE_BUILT_IN[ext])
        }
        return order.any { runAudioCut(input, output, ext, startMs, endMs, toEnd, lengthMs, it, eta, onProgress) }
    }

    private val MP3_RATES = listOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)

    private fun matchBitrate(args: List<String>, input: String, durationMs: Long): List<String> {
        val codec = args.getOrNull(1) ?: return args
        if (codec !in setOf("libmp3lame", "aac", "libopus")) return args
        val bytes = runCatching { AppFileSystem.metadataOrNull(input.toPath())?.size }.getOrNull() ?: 0L
        if (bytes <= 0L || durationMs <= 0L) return args
        val kbps = (bytes * 8L / durationMs).toInt().coerceIn(32, 320)
        val rate = if (codec == "libmp3lame") MP3_RATES.firstOrNull { it >= kbps } ?: 320 else kbps
        return listOf("-c:a", codec, "-b:a", "${rate}k")
    }

    private suspend fun runAudioCut(
        input: String,
        output: String,
        ext: String,
        startMs: Long,
        endMs: Long,
        toEnd: Boolean,
        lengthMs: Long,
        codec: List<String>,
        eta: CutEta,
        onProgress: (VideoCutProgress) -> Unit
    ): Boolean = coroutineScope {
        val progress = progressFile()
        val partial = output.substringBeforeLast('.') + ".part.$ext"
        val args = buildList {
            addAll(listOf("-y", "-nostdin", "-v", "error", "-progress", progress.toString(), "-i", input))
            if (startMs > 0L) addAll(listOf("-ss", seconds(startMs)))
            if (!toEnd) addAll(listOf("-t", seconds(endMs - startMs)))
            addAll(listOf("-map", "0:a:0", "-vn", "-sn", "-dn", "-map_metadata", "0", "-map_chapters", "-1"))
            addAll(codec)
            AUDIO_FORMAT[ext]?.let { addAll(listOf("-f", it)) }
            if (ext == "m4a") addAll(listOf("-movflags", "+faststart"))
            add(partial)
        }
        val watcher = launch {
            while (isActive) {
                delay(400)
                val reached = readOutTimeMs(progress)
                onProgress(eta.update(if (lengthMs > 0L) reached.toFloat() / lengthMs else 0f))
            }
        }
        var ok = false
        try {
            ok = runLocalFfmpeg(args, CUT_TIMEOUT_MS)
            val made = partial.toPath()
            ok = ok && (AppFileSystem.metadataOrNull(made)?.size ?: 0L) > 0L &&
                    runCatching { AppFileSystem.atomicMove(made, output.toPath()) }.isSuccess
            if (ok) onProgress(eta.update(1f))
            ok
        } finally {
            watcher.cancel()
            runCatching { AppFileSystem.delete(progress) }
            if (!ok) withContext(NonCancellable) { deleteWhenFree(partial) }
        }
    }

    suspend fun waveform(input: String, bars: Int, durationMs: Long = 0L): List<Float> {
        if (bars <= 0) return emptyList()
        val raw = progressFile().toString() + ".wav"
        val rate = when {
            durationMs > 3 * 60 * 60 * 1000L -> 400
            durationMs > 30 * 60 * 1000L -> 1000
            else -> 4000
        }
        return try {
            val ok = runLocalFfmpeg(
                listOf(
                    "-y", "-nostdin", "-v", "error", "-i", input, "-map", "0:a:0", "-vn",
                    "-ac", "1", "-ar", rate.toString(), "-c:a", "pcm_s16le", "-f", "wav", raw
                ),
                10L * 60 * 1000
            )
            if (!ok) emptyList() else peaksOf(wavData(AppFileSystem.read(raw.toPath()) { readByteArray() }), bars)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { AppFileSystem.delete(raw.toPath()) }
        }
    }

    fun wavData(wav: ByteArray): ByteArray {
        var i = 12
        while (i + 8 <= wav.size) {
            val id = wav.decodeToString(i, i + 4)
            val size = (wav[i + 4].toInt() and 0xff) or ((wav[i + 5].toInt() and 0xff) shl 8) or
                    ((wav[i + 6].toInt() and 0xff) shl 16) or ((wav[i + 7].toInt() and 0xff) shl 24)
            if (id == "data") {
                val end = if (size <= 0 || i + 8 + size > wav.size) wav.size else i + 8 + size
                return wav.copyOfRange(i + 8, end)
            }
            if (size < 0) break
            i += 8 + size + (size and 1)
        }
        return ByteArray(0)
    }

    fun peaksOf(pcm: ByteArray, bars: Int): List<Float> {
        val samples = pcm.size / 2
        if (samples == 0 || bars <= 0) return emptyList()
        val out = FloatArray(bars)
        for (b in 0 until bars) {
            val from = (b.toLong() * samples / bars).toInt().coerceAtMost(samples - 1)
            val to = ((b + 1).toLong() * samples / bars).toInt().coerceIn(from + 1, samples)
            var peak = 0
            for (i in from until to) {
                val v = (pcm[2 * i].toInt() and 0xff) or (pcm[2 * i + 1].toInt() shl 8)
                val a = if (v < 0) -v else v
                if (a > peak) peak = a
            }
            out[b] = (peak / 32768f).coerceIn(0f, 1f)
        }
        val top = out.maxOrNull()?.takeIf { it > 0f } ?: return out.toList()
        return out.map { it / top }
    }

    suspend fun deleteWhenFree(path: String) {
        val file = path.toPath()
        repeat(25) {
            if (runCatching { AppFileSystem.delete(file) }.isSuccess && !AppFileSystem.exists(file)) return
            delay(200)
        }
    }

    private const val CUT_TIMEOUT_MS = 12L * 60 * 60 * 1000

    private fun seconds(ms: Long): String = "${ms / 1000}.${(ms % 1000).toString().padStart(3, '0')}"

    private fun progressFile(): Path =
        "${PathResolver().getTempDirectory().trimEnd('/', '\\')}/fetchjet-cut-${currentEpochMs()}-${kotlin.random.Random.nextInt(1000, 9999)}.progress".toPath()

    private fun readOutTimeMs(file: Path): Long {
        val text = runCatching { AppFileSystem.read(file) { readUtf8() } }.getOrNull() ?: return 0L
        val micros = text.lineSequence()
            .filter { it.startsWith("out_time_us=") || it.startsWith("out_time_ms=") }
            .mapNotNull { it.substringAfter('=').trim().toLongOrNull() }
            .lastOrNull() ?: return 0L
        return (micros / 1000L).coerceAtLeast(0L)
    }
}
