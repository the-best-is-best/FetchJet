package com.michelle.raouf.fetch_jet.feature.media_extractor

private val MEDIA_FILE_EXTENSIONS = setOf(
    "mp4", "mkv", "webm", "mov", "m4v", "avi", "flv", "3gp", "ts",
    "m4a", "mp3", "aac", "opus", "ogg", "wav", "flac"
)

/**
 * [name] ending in a video or sound format: ffmpeg picks what to write from it. "Ep. 3" has a dot
 * but no format, so [ext] is added to it too.
 */
fun withMediaExtension(name: String, ext: String = "mp4"): String =
    if (name.substringAfterLast('.', "").lowercase() in MEDIA_FILE_EXTENSIONS) name
    else "${name.trimEnd('.', ' ')}.${ext.ifBlank { "mp4" }}"
