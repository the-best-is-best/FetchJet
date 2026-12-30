package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.math.round

private const val URL_HEX_DIGITS = "0123456789ABCDEF"

private val FFMPEG_DURATION_REGEX = Regex("""Duration:\s*(\d+):(\d+):(\d+(?:\.\d+)?)""")

internal fun parseTimeToSeconds(timeStr: String?): Double {
    if (timeStr.isNullOrBlank()) return 0.0
    val cleaned = timeStr.trim()
    val parts = cleaned.split(":")
    return try {
        when (parts.size) {
            3 -> (parts[0].toDoubleOrNull() ?: 0.0) * 3600.0 + (parts[1].toDoubleOrNull()
                ?: 0.0) * 60.0 + (parts[2].toDoubleOrNull() ?: 0.0)
            2 -> (parts[0].toDoubleOrNull() ?: 0.0) * 60.0 + (parts[1].toDoubleOrNull() ?: 0.0)
            1 -> parts[0].toDoubleOrNull() ?: 0.0
            else -> 0.0
        }
    } catch (_: Exception) {
        0.0
    }
}

internal fun formatDurationSeconds(totalSeconds: Long): String {
    val s = if (totalSeconds < 0) 0L else totalSeconds
    val hours = s / 3600
    val minutes = (s % 3600) / 60
    val seconds = s % 60
    return if (hours > 0) {
        "${hours.toString().padStart(2, '0')}:${
            minutes.toString().padStart(2, '0')
        }:${seconds.toString().padStart(2, '0')}"
    } else {
        "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    }
}

fun parseDurationFromFfmpegOutput(output: String): Long {
    val match = FFMPEG_DURATION_REGEX.find(output) ?: return 0L
    val hours = match.groupValues[1].toLongOrNull() ?: 0L
    val minutes = match.groupValues[2].toLongOrNull() ?: 0L
    val seconds = match.groupValues[3].toDoubleOrNull()?.let { round(it).toLong() } ?: 0L
    return (hours * 3600L) + (minutes * 60L) + seconds
}

internal fun encodeMediaProbeUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    val sb = StringBuilder(trimmed.length)
    for (ch in trimmed) {
        when {
            ch.code in 33..126 -> sb.append(ch)
            ch == ' ' -> sb.append("%20")
            else -> appendPercentEncoded(sb, ch)
        }
    }
    return sb.toString()
}

internal fun encodeStrictProbeUrl(rawUrl: String): String {
    val clean = rawUrl.trim()
    val sb = StringBuilder(clean.length)
    for (ch in clean) {
        when {
            isStrictSafeUrlChar(ch) -> sb.append(ch)
            ch == ' ' -> sb.append("%20")
            else -> appendPercentEncoded(sb, ch)
        }
    }
    return sb.toString()
}

private fun isStrictSafeUrlChar(ch: Char): Boolean =
    ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' ||
        ch == ':' || ch == '/' || ch == '?' || ch == '&' || ch == '=' ||
        ch == '%' || ch == '.' || ch == '-' || ch == '_' || ch == '~' ||
        ch == '+' || ch == '#' || ch == '@' || ch == '!' || ch == '$' ||
        ch == '\'' || ch == '(' || ch == ')' || ch == '*' || ch == ',' || ch == ';'

private fun appendPercentEncoded(sb: StringBuilder, ch: Char) {
    for (b in ch.toString().encodeToByteArray()) {
        val v = b.toInt() and 0xFF
        sb.append('%').append(URL_HEX_DIGITS[v ushr 4]).append(URL_HEX_DIGITS[v and 15])
    }
}
