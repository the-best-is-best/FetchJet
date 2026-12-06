package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.media_extractor.HlsDownloader
import com.michelle.raouf.fetch_jet.feature.media_extractor.hasFileExtension
import com.michelle.raouf.fetch_jet.feature.media_extractor.withoutFileExtension

fun shownSuggestedName(engine: EngineType, suggestedFileName: String): String =
    if (engine == EngineType.MEDIA_STREAM) withoutFileExtension(suggestedFileName) else suggestedFileName

fun typedNameHasExtension(engine: EngineType, typedFileName: String): Boolean {
    val name = typedFileName.trim()
    return engine == EngineType.MEDIA_STREAM && '.' in name && name.substringAfterLast('.').none { it.isWhitespace() }
}

fun addDialogFileName(engine: EngineType, suggestedFileName: String, typedFileName: String): String {
    if (typedFileName.isEmpty()) return suggestedFileName
    val ext = suggestedFileName.substringAfterLast('.', "")
    return if (engine == EngineType.MEDIA_STREAM && ext.isNotEmpty() && !hasFileExtension(typedFileName)) "$typedFileName.$ext"
    else typedFileName
}

fun isStreamPlaylistUrl(url: String): Boolean =
    HlsDownloader.isHlsUrl(url) || url.substringBefore('?').substringBefore('#').endsWith(".mpd", ignoreCase = true)

fun addNeedsFileName(
    engine: EngineType,
    url: String,
    suggestedFileName: String,
    typedFileName: String,
    listOrPlaylist: Boolean
): Boolean = (engine == EngineType.HTTP_DIRECT || (engine == EngineType.MEDIA_STREAM && isStreamPlaylistUrl(url))) &&
        url.isNotBlank() &&
        !listOrPlaylist &&
        suggestedFileName.isBlank() &&
        typedFileName.isBlank()
