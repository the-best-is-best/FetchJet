package com.michelle.raouf.fetch_jet.utils

import com.michelle.raouf.fetch_jet.feature.media_extractor.ClipTime
import kotlin.math.round

fun ltr(text: String): String = if (text.isEmpty()) text else "\u2066$text\u2069"

/**
 * Formats a raw byte count into human-readable digital storage units (B, KB, MB, GB, TB).
 */
fun formatBytes(bytes: Long): String = ltr(formatBytesPlain(bytes))

fun isEstimatedTaskTotal(task: com.michelle.raouf.fetch_jet.domain.model.DownloadTask): Boolean =
    task.totalBytes > 0L && task.status != com.michelle.raouf.fetch_jet.domain.model.DownloadStatus.COMPLETED &&
        ((task.approximateTotalBytes > 0L && task.approximateTotalBytes == task.totalBytes) ||
            (task.engineType == com.michelle.raouf.fetch_jet.domain.model.EngineType.MEDIA_STREAM &&
                !task.clipByCutting &&
                (!task.clipStart.isNullOrBlank() || !task.clipEnd.isNullOrBlank())))

fun formatTaskRowSize(task: com.michelle.raouf.fetch_jet.domain.model.DownloadTask): String {
    if (task.status == com.michelle.raouf.fetch_jet.domain.model.DownloadStatus.COMPLETED) {
        return when {
            task.totalBytes > 0L -> formatBytes(task.totalBytes)
            task.downloadedBytes > 0L -> formatBytes(task.downloadedBytes)
            else -> ""
        }
    }
    if (task.totalBytes <= 0L && task.downloadedBytes <= 0L) return "—"
    val total = if (task.totalBytes > 0L) {
        (if (isEstimatedTaskTotal(task)) "~" else "") + formatBytes(task.totalBytes)
    } else "—"
    return ltr(formatBytesPlain(task.downloadedBytes) + " / " + total.removeSurrounding("\u2066", "\u2069"))
}

fun formatTaskDetailsBytes(
    task: com.michelle.raouf.fetch_jet.domain.model.DownloadTask,
    unknownLabel: String
): String {
    val estimated = isEstimatedTaskTotal(task)
    if (task.status == com.michelle.raouf.fetch_jet.domain.model.DownloadStatus.COMPLETED ||
        (task.totalBytes > 0L && task.downloadedBytes == task.totalBytes && !estimated)
    ) {
        return formatBytes(if (task.totalBytes > 0L) task.totalBytes else task.downloadedBytes)
    }
    val total = if (task.totalBytes > 0L) {
        (if (estimated) "~" else "") + formatBytes(task.totalBytes)
    } else unknownLabel
    return "${formatBytes(task.downloadedBytes)} / $total"
}

private fun formatBytesPlain(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.size - 1) {
        value /= 1024.0
        unitIndex++
    }
    val formatted = (value * 10).toLong() / 10.0
    return "$formatted ${units[unitIndex]}"
}

/**
 * Formats size in bytes specifically for media stream choices (KB/MB).
 */
fun formatSizeDisplay(sizeBytes: Long): String = ltr(formatSizeDisplayPlain(sizeBytes))

private fun formatSizeDisplayPlain(sizeBytes: Long): String {
    if (sizeBytes <= 0L) return ""
    val mb = sizeBytes.toDouble() / (1024.0 * 1024.0)
    return if (mb >= 1.0) {
        val rounded = (mb * 10).toLong() / 10.0
        "$rounded MB"
    } else {
        val kb = sizeBytes / 1024
        "$kb KB"
    }
}

/**
 * Formats a raw transfer speed (bytes/sec) according to the user's preferred display unit.
 */
fun formatSpeed(bytesPerSec: Long, unit: String = "MB/s"): String =
    ltr(formatSpeedPlain(bytesPerSec, unit))

private fun formatSpeedPlain(bytesPerSec: Long, unit: String): String {
    val normalizedUnit = when (unit) {
        "BYTES_PER_SEC" -> "MB/s"
        "BITS_PER_SEC" -> "Mbps"
        "BOTH" -> "MB/s"
        else -> unit
    }
    if (bytesPerSec <= 0L) {
        return when (normalizedUnit) {
            "KB/s" -> "0 KB/s"
            "Kbps" -> "0 Kbps"
            "Mbps" -> "0 Mbps"
            else -> "0 KB/s"
        }
    }

    return when (normalizedUnit) {
        "MB/s" -> {
            if (bytesPerSec < 1024L) {
                "$bytesPerSec B/s"
            } else if (bytesPerSec < 1024L * 1024L) {
                val kb = bytesPerSec.toDouble() / 1024.0
                val formatted = round(kb * 10) / 10.0
                "$formatted KB/s"
            } else if (bytesPerSec < 10L * 1024L * 1024L) {
                val mb = bytesPerSec.toDouble() / (1024.0 * 1024.0)
                val formatted = round(mb * 100) / 100.0
                "$formatted MB/s"
            } else {
                val mb = bytesPerSec.toDouble() / (1024.0 * 1024.0)
                val formatted = round(mb * 10) / 10.0
                "$formatted MB/s"
            }
        }

        "KB/s" -> {
            val kb = bytesPerSec.toDouble() / 1024.0
            val formatted = round(kb * 10) / 10.0
            "$formatted KB/s"
        }

        "Kbps" -> {
            val bits = bytesPerSec.toDouble() * 8.0
            val kbps = bits / 1000.0
            val formatted = round(kbps * 10) / 10.0
            "$formatted Kbps"
        }

        else -> { // "Mbps"
            val bits = bytesPerSec.toDouble() * 8.0
            val mbps = bits / 1_000_000.0
            if (mbps < 0.1) {
                val kbps = bits / 1000.0
                val formatted = round(kbps * 10) / 10.0
                "$formatted Kbps"
            } else if (mbps < 10.0) {
                val formatted = round(mbps * 100) / 100.0
                "$formatted Mbps"
            } else {
                val formatted = round(mbps * 10) / 10.0
                "$formatted Mbps"
            }
        }
    }
}

/**
 * Decodes escaped Unicode sequences (such as \u0627 or _u0627) into actual readable characters.
 */
fun decodeUnicodeText(input: String): String {
    val regex = Regex("""(?:\\u|_u)([0-9a-fA-F]{4})""")
    return regex.replace(input) { m ->
        try {
            val codePoint = m.groupValues[1].toInt(16)
            codePoint.toChar().toString()
        } catch (_: Exception) {
            m.value
        }
    }
}

fun formatSecondsToHhMm(totalSeconds: Long): String = ClipTime.format(totalSeconds)

fun parseHhMmToSeconds(hhMm: String): Long = ClipTime.wholeSeconds(hhMm)

/**
 * Formats total seconds into a friendly description including hours, minutes, and seconds.
 */
fun formatSecondsToDisplayFriendly(totalSeconds: Long): String {
    val s = if (totalSeconds < 0L) 0L else totalSeconds
    val hours = s / 3600
    val minutes = (s % 3600) / 60
    val seconds = s % 60
    return when {
        hours > 0 && minutes > 0 && seconds > 0 -> "${hours}h ${minutes}m ${seconds}s"
        hours > 0 && minutes > 0 -> "${hours}h ${minutes}m"
        hours > 0 && seconds > 0 -> "${hours}h ${seconds}s"
        hours > 0 -> "${hours}h"
        minutes > 0 && seconds > 0 -> "${minutes}m ${seconds}s"
        minutes > 0 -> "${minutes}m"
        else -> "${seconds}s"
    }
}