package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.http_downloader.LinkProbeCode
import com.michelle.raouf.fetch_jet.feature.http_downloader.LinkProbeResult
import com.michelle.raouf.fetch_jet.feature.http_downloader.canProbeLink
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TestLinkUi(
    val url: String,
    val testing: Boolean = true,
    val result: LinkProbeResult? = null,
    /** Media mode: the answer comes from reading the video page, not from probing a file. */
    val mediaText: String? = null,
    val mediaGood: Boolean = false,
    /** Media mode: the site wants a sign-in; the site to sign in to. */
    val signInSite: String? = null,
    val modelPicker: ModelPicker? = null,
    val modelFiles: List<ModelFile> = emptyList()
) {
    val ok: Boolean get() = if (mediaText != null) mediaGood else result is LinkProbeResult.Ok
}

fun DashboardUiState.canTestLink(): Boolean =
    linkList.isEmpty() && (publicModelId(inputUrl) != null || canProbeLink(inputUrl))

/** What to say about a site yt-dlp will never support (DRM, or refused for good). */
internal fun refusedSiteText(reason: com.michelle.raouf.fetch_jet.feature.media_extractor.RefusedSites.Reason): String =
    if (reason == com.michelle.raouf.fetch_jet.feature.media_extractor.RefusedSites.Reason.DRM) LocalizationManager.Strings.sysDrmProtected
    else LocalizationManager.Strings.sysSiteRefused

internal fun DashboardViewModel.testLink() {
    val state = _uiState.value
    if (!state.canTestLink() || state.testLink?.testing == true) return
    publicModelId(state.inputUrl)?.let { id ->
        val pending = TestLinkUi(state.inputUrl)
        _uiState.update { it.copy(testLink = pending) }
        testLinkJob?.cancel()
        testLinkJob = scope.launch {
            val info = inspectModel(id, pinnedRevision(pending.url))
            _uiState.update { current ->
                if (current.inputUrl != pending.url || current.testLink !== pending || !current.isAddDialogVisible) current
                else current.copy(testLink = pending.copy(testing = false, mediaText = "Hugging Face · " + info.message(modelLabels(LocalizationManager.Strings.localeCode)),
                    mediaGood = info.files.isNotEmpty(), modelPicker = info.picker, modelFiles = info.files))
            }
        }
        return
    }
    com.michelle.raouf.fetch_jet.feature.media_extractor.RefusedSites.reasonFor(state.inputUrl)?.let { reason ->
        testLinkJob?.cancel()
        _uiState.update {
            it.copy(testLink = TestLinkUi(url = state.inputUrl.trim(), testing = false, mediaText = refusedSiteText(reason), mediaGood = false))
        }
        return
    }
    if (state.detectedEngine == EngineType.MEDIA_STREAM) {
        testMediaLink(state.inputUrl.trim())
        return
    }
    val shown = state.inputUrl
    val url = com.michelle.raouf.fetch_jet.feature.queue_manager.codeHostRawUrl(shown.trim())
    testLinkJob?.cancel()
    linkProbeCache.remove(shown.trim())
    _uiState.update { it.copy(testLink = TestLinkUi(url = url)) }
    testLinkJob = scope.launch {
        val probed = probedLink(shown)
        val result = if (probed is LinkProbeResult.Ok && probed.fileName.isNotBlank()) {
            probed.copy(fileName = queueRepository.pathResolver.sanitizeFileName(probed.fileName))
        } else probed
        _uiState.update { st ->
            val current = st.testLink
            if (current != null && current.testing && current.url == url) {
                val needsLogin = result is LinkProbeResult.Failed && result.code == LinkProbeCode.LOGIN_NEEDED
                st.copy(
                    testLink = current.copy(
                        testing = false,
                        result = result,
                        signInSite = if (needsLogin) signInSiteOf(url).ifBlank { null } else null
                    )
                )
            } else st
        }
        val serverName = (result as? LinkProbeResult.Ok)?.fileName.orEmpty()
        if (serverName.isNotBlank() && _uiState.value.inputUrl == shown) {
            probedNameUrl = shown.trim()
            probedName = serverName
            refreshSuggestedFileName()
        }
    }
}

/** "https://host" of a link: what the sign-in card is opened for. */
internal fun signInSiteOf(url: String): String = runCatching {
    if (!url.trim().startsWith("http", ignoreCase = true)) return@runCatching ""
    io.ktor.http.Url(url.trim()).let {
        val port = if (it.specifiedPort in 1..65535 && it.specifiedPort != it.protocol.defaultPort) ":${it.specifiedPort}" else ""
        "${it.protocol.name}://${it.host}$port"
    }
}.getOrDefault("")

/** Media mode: a video page is not a file, so the answer is whether the video could be read. */
private fun DashboardViewModel.testMediaLink(url: String) {
    testLinkJob?.cancel()
    _uiState.update { it.copy(testLink = TestLinkUi(url = url)) }
    testLinkJob = scope.launch {
        val s0 = _uiState.value
        if (!s0.isInspectingMedia && s0.inspectMediaError == null &&
            s0.inspectedMediaQualities.isEmpty() && s0.inspectedPlaylist == null
        ) {
            inspectMedia()
            kotlinx.coroutines.delay(150)
        }
        val s = _uiState.first { !it.isInspectingMedia }
        if (s.inputUrl.trim() != url) return@launch
        val strings = LocalizationManager.Strings
        val playlist = s.inspectedPlaylist
        val signInSite = if (s.inspectMediaError != null) s.inspectMediaSignInSite else null
        val (text, good) = when {
            s.inspectMediaError != null -> s.inspectMediaError to false
            playlist != null ->
                "${strings.testLinkOk} · ${
                    playlist.entries.size.let { total ->
                        val picked = playlist.entries.count { it.isSelected }
                        if (playlist.photoPost) photoAlbumSummary(playlist) else strings.playlistSummary(total, picked)
                    }
                }" to true
            s.inspectedMediaQualities.isNotEmpty() ->
                listOfNotNull(strings.testLinkOk, s.inspectedMediaTitle?.takeIf { it.isNotBlank() })
                    .joinToString(" · ") to true
            else -> strings.sysUnableToFetchFormats to false
        }
        _uiState.update { st ->
            val current = st.testLink
            if (current != null && current.testing && current.url == url) {
                st.copy(testLink = current.copy(testing = false, mediaText = text, mediaGood = good, signInSite = signInSite))
            } else st
        }
    }
}

internal fun DashboardViewModel.startNameProbe(url: String) {
    nameProbeJob?.cancel()
    val state = _uiState.value
    if (publicModelId(url) != null || state.detectedEngine != EngineType.HTTP_DIRECT || state.linkList.isNotEmpty() || !canProbeLink(url) || probedNameUrl == url) return
    nameProbeJob = scope.launch {
        kotlinx.coroutines.delay(700)
        val probed = probedLink(url)
        val name = (probed as? LinkProbeResult.Ok)?.fileName.orEmpty()
        if (name.isBlank() || _uiState.value.inputUrl.trim() != url) return@launch
        probedNameUrl = url
        probedName = queueRepository.pathResolver.sanitizeFileName(name)
        refreshSuggestedFileName()
    }
}

internal fun DashboardViewModel.clearTestLink() {
    testLinkJob?.cancel()
    testLinkJob = null
    _uiState.update { if (it.testLink == null) it else it.copy(testLink = null) }
}

fun testLinkText(test: TestLinkUi?, engine: EngineType, suggestedFileName: String, formatSize: (Long) -> String): String {
    if (test == null || test.testing) return ""
    if (test.modelFiles.isNotEmpty()) return buildString {
        append(test.mediaText)
        test.modelFiles.take(6).forEach { file ->
            append("\n").append(file.name.take(90)).append(" · ").append(file.bytes?.let(formatSize) ?: "—")
            if (file.sha256 != null) append(" · SHA-256 ").append(file.sha256.take(12)).append("…")
        }
        if (test.modelFiles.size > 6) append("\n… +").append(test.modelFiles.size - 6)
    }
    test.mediaText?.let { return it }
    val strings = LocalizationManager.Strings
    return when (val result = test.result) {
        null -> ""
        is LinkProbeResult.Ok -> buildString {
            append(strings.testLinkOk)
            append(" · ")
            if (result.sizeBytes > 0L) {
                append(formatSize(result.sizeBytes))
                append(" · ")
                append(if (result.resumable) strings.testLinkResumable else strings.testLinkNotResumable)
            } else append(strings.testLinkSizeUnknown)
            if (result.fileName.isNotBlank() && result.fileName != suggestedFileName) {
                append(" · ")
                append(strings.testLinkServerName)
                append(": ")
                append(result.fileName)
            }
        }

        is LinkProbeResult.Failed -> {
            val text = when (result.code) {
                LinkProbeCode.REFUSED -> strings.testLinkRefused
                LinkProbeCode.NOT_FOUND -> strings.testLinkNotFound
                LinkProbeCode.LOGIN_NEEDED -> strings.testLinkLoginNeeded
                LinkProbeCode.BUSY -> strings.testLinkServerBusy
                LinkProbeCode.SERVER_ERROR -> strings.testLinkServerError
                LinkProbeCode.WEB_PAGE ->
                    if (engine == EngineType.MEDIA_STREAM) strings.testLinkVideoPage else strings.testLinkWebPage
                LinkProbeCode.ROBOT -> strings.testLinkRobot
                LinkProbeCode.TIMEOUT -> strings.testLinkTimeout
                LinkProbeCode.NO_CONNECTION -> strings.testLinkNoConnection
                LinkProbeCode.SECURE_FAILED -> strings.testLinkSecureFailed
                LinkProbeCode.REDIRECTS -> strings.testLinkRedirects
                LinkProbeCode.INVALID_LINK -> strings.testLinkInvalid
                LinkProbeCode.FOLDER -> strings.testLinkFolder
                LinkProbeCode.FTP_LOGIN -> strings.testLinkFtpLogin
                LinkProbeCode.FTP_PROXY -> strings.testLinkFtpProxy
                LinkProbeCode.FTP_NO_TOOL -> strings.testLinkFtpNoTool
                LinkProbeCode.FTP_ERROR -> strings.testLinkFtpError
                else -> strings.testLinkHttpError
            }
            val numbered = result.status >= 300 && result.code in setOf(
                LinkProbeCode.REFUSED, LinkProbeCode.NOT_FOUND, LinkProbeCode.LOGIN_NEEDED,
                LinkProbeCode.BUSY, LinkProbeCode.SERVER_ERROR, LinkProbeCode.HTTP_ERROR
            )
            if (numbered) "$text (${result.status})" else text
        }
    }
}
