package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import okio.Path.Companion.toPath

const val FETCHJET_EJS_CACHE_PLUGIN_PY =
    """from yt_dlp.extractor.youtube.jsc._builtin.ejs import EJSBaseJCP

EJSBaseJCP._ENABLE_PREPROCESSED_PLAYER_CACHE = True
"""

fun ensureEjsCachePluginDir(pluginDirsRoot: String): String? =
    writePlugin(pluginDirsRoot, "fetchjet_ejs_cache.py", FETCHJET_EJS_CACHE_PLUGIN_PY)
        ?.also { ensureTikTokPhotoPluginDir(pluginDirsRoot) }

fun ensureTikTokPhotoPluginDir(pluginDirsRoot: String): String? =
    writePlugin(pluginDirsRoot, "fetchjet_tiktok_photo.py", FETCHJET_TIKTOK_PHOTO_PLUGIN_PY)
        .also { writePlugin(pluginDirsRoot, "fetchjet_instagram_post.py", FETCHJET_INSTAGRAM_POST_PLUGIN_PY) }
        .also { writePlugin(pluginDirsRoot, "fetchjet_x_post.py", FETCHJET_X_POST_PLUGIN_PY) }
        .also { writePlugin(pluginDirsRoot, "fetchjet_pinterest_post.py", FETCHJET_PINTEREST_POST_PLUGIN_PY) }
        .also { writePlugin(pluginDirsRoot, "fetchjet_reddit_post.py", FETCHJET_REDDIT_POST_PLUGIN_PY) }
        .also { writePlugin(pluginDirsRoot, "fetchjet_youtube_post.py", FETCHJET_YOUTUBE_POST_PLUGIN_PY) }

private fun writePlugin(pluginDirsRoot: String, name: String, text: String): String? = try {
    val root = pluginDirsRoot.trimEnd('/', '\\').toPath()
    val file = root / "fetchjet" / "yt_dlp_plugins" / "extractor" / name
    val fs = AppFileSystem
    val current = if (fs.exists(file)) fs.read(file) { readUtf8() } else null
    if (current != text) {
        file.parent?.let { fs.createDirectories(it) }
        fs.write(file) { writeUtf8(text) }
    }
    root.toString()
} catch (_: Throwable) {
    null
}

fun pruneEjsPlayerCache(cacheDir: String, keep: Int = 2) {
    try {
        val dir = cacheDir.trimEnd('/', '\\').toPath() / "challenge-solver"
        val fs = AppFileSystem
        if (!fs.exists(dir)) return
        fs.list(dir)
            .filter { it.name.startsWith("player") }
            .sortedByDescending { fs.metadataOrNull(it)?.lastModifiedAtMillis ?: 0L }
            .drop(keep)
            .forEach { fs.delete(it) }
    } catch (_: Throwable) {
    }
}
