package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.util.fileChecksumHex
import okio.Path.Companion.toPath

internal const val GALLERY_CLI_VERSION = "1.32.23"
internal const val GALLERY_CLI_OUTPUT_LIMIT = 2 * 1024 * 1024
internal const val GALLERY_CLI_TIMEOUT_MS = 35_000L
internal data class GalleryCliApproval(val path: String, val sha256: String)

internal fun galleryCliApproval(approved: String?, path: String?, digest: String?): GalleryCliApproval? {
    if (approved != "1" || path.isNullOrBlank() || digest == null ||
        !digest.matches(Regex("""[0-9a-fA-F]{64}""")) || path.any { it < ' ' }
    ) return null
    val file = try { path.toPath() } catch (_: Exception) { return null }
    if (!file.isAbsolute || file.name.lowercase() !in setOf("gallery-dl", "gallery-dl.exe")) return null
    return GalleryCliApproval(path, digest.lowercase())
}

internal fun galleryCliHashMatches(approval: GalleryCliApproval): Boolean {
    val meta = AppFileSystem.metadataOrNull(approval.path.toPath()) ?: return false
    return meta.isRegularFile && meta.symlinkTarget == null &&
        (meta.size ?: 0) in 1..(256L * 1024 * 1024) &&
        fileChecksumHex(approval.path, "sha256") == approval.sha256
}

internal val galleryCliEnvironment = mapOf(
    "PYTHONPATH" to null,
    "PYTHONHOME" to null,
    "PYTHONUSERBASE" to null,
    "PYTHONSTARTUP" to null,
    "PYTHONNOUSERSITE" to "1",
    "PYTHONDONTWRITEBYTECODE" to "1",
    "PYTHONUTF8" to "1",
)

internal suspend fun verifiedGalleryAlbum(
    source: GalleryAlbumSource,
    approval: GalleryCliApproval,
    matches: (GalleryCliApproval) -> Boolean,
    run: suspend (List<String>, Long) -> GalleryToolOutput?,
): MediaPlaylist? {
    if (!matches(approval)) return null
    val version = run(listOf(approval.path, "--config-ignore", "--version"), 10_000) ?: return null
    if (version.exitCode != 0 || version.timedOut || version.overflow ||
        version.stdout.trim() != GALLERY_CLI_VERSION || !matches(approval)
    ) return null
    val output = run(
        listOf(approval.path, "--config-ignore", "--no-input", "--cache-file", ":memory:",
            "--no-postprocessors", "--dump-json", "--", source.url),
        GALLERY_CLI_TIMEOUT_MS,
    ) ?: return null
    return parseGalleryAlbum(source, output)
}
