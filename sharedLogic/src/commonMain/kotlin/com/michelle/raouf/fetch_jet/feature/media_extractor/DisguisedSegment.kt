package com.michelle.raouf.fetch_jet.feature.media_extractor

private const val TS_PACKET = 188
private const val TS_SYNC: Byte = 0x47
private const val DISGUISE_LIMIT = 64 * 1024
internal const val DISGUISE_HEAD = DISGUISE_LIMIT + 2 * TS_PACKET

private val IMAGE_STARTS = listOf(
    byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
    byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
    byteArrayOf(0x47, 0x49, 0x46, 0x38),
    byteArrayOf(0x42, 0x4D),
)

/**
 * Some video hosts put a tiny picture in front of every part of a stream. A browser's player skips
 * to the video, ffmpeg reads the picture and gives up. The number of bytes in front of the first
 * MPEG-TS packet of such a part, 0 for any other part.
 */
fun disguiseLength(head: ByteArray): Int {
    if (IMAGE_STARTS.none { start -> head.size > start.size && start.indices.all { head[it] == start[it] } }) return 0
    for (i in 1 until minOf(head.size - 2 * TS_PACKET, DISGUISE_LIMIT)) {
        if (head[i] == TS_SYNC && head[i + TS_PACKET] == TS_SYNC && head[i + 2 * TS_PACKET] == TS_SYNC) return i
    }
    return 0
}
