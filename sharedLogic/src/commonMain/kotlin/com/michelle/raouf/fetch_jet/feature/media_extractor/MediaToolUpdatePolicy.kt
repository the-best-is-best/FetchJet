package com.michelle.raouf.fetch_jet.feature.media_extractor

internal fun exactMediaReleaseTag(value: String?): String? = value?.takeIf {
    it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) &&
        !it.equals("latest", ignoreCase = true) && ".." !in it
}

internal fun publishedToolDigest(manifest: String, asset: String): String? {
    if (!asset.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) ||
        ".." in asset || manifest.length > 1024 * 1024) return null
    val entry = Regex("^([0-9a-fA-F]{64})[ \\t]+\\*?([^\\r\\n]+)$")
    val matching = manifest.lineSequence()
        .mapNotNull { entry.matchEntire(it.trim()) }
        .filter { it.groupValues[2] == asset }
        .map { it.groupValues[1].lowercase() }
        .take(2)
        .toList()
    return matching.singleOrNull()
}

internal class MediaToolDirectorySwap(
    private val exists: (String) -> Boolean,
    private val move: (String, String) -> Boolean,
    private val remove: (String) -> Boolean,
) {
    fun recover(live: String, backup: String): Boolean {
        if (live == backup) return false
        return exists(live) || !exists(backup) || move(backup, live)
    }

    fun activate(live: String, staged: String, backup: String, usableLive: () -> Boolean): Boolean {
        if (setOf(live, staged, backup).size != 3 || !exists(staged)) return false
        if (!recover(live, backup)) return false
        if (exists(backup)) {
            if (!exists(live) || !usableLive() || !remove(backup)) return false
        }
        if (exists(live) && !move(live, backup)) return false
        if (move(staged, live)) return true
        if (!exists(live) && exists(backup)) move(backup, live)
        return false
    }
}

internal fun ffmpegVersionAtLeast(output: String, major: Int, minor: Int): Boolean {
    val version = Regex("""(?m)^ffmpeg version n?(\d+)\.(\d+)(?:[.\s-]|$)""").find(output) ?: return false
    val actualMajor = version.groupValues[1].toIntOrNull() ?: return false
    val actualMinor = version.groupValues[2].toIntOrNull() ?: return false
    return actualMajor > major || (actualMajor == major && actualMinor >= minor)
}
