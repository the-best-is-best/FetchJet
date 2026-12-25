package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.flow.update
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.site_grabber.GrabOptions
import com.michelle.raouf.fetch_jet.feature.site_grabber.GrabResult
import com.michelle.raouf.fetch_jet.feature.site_grabber.HttpPageFetcher
import com.michelle.raouf.fetch_jet.feature.site_grabber.PageFetcher
import com.michelle.raouf.fetch_jet.feature.site_grabber.PageLinks
import com.michelle.raouf.fetch_jet.feature.site_grabber.SiteGrabber
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

fun grabGroupName(folder: String): String {
    val s = LocalizationManager.Strings
    return when (folder) {
        "Video" -> s.grabGroupVideo
        "Music" -> s.grabGroupMusic
        "Archives" -> s.grabGroupArchives
        "Documents" -> s.grabGroupDocuments
        "Programs" -> s.grabGroupPrograms
        "Images" -> s.grabGroupImages
        else -> s.grabGroupOther
    }
}

fun grabDepthName(depth: Int): String {
    val s = LocalizationManager.Strings
    return when (depth) {
        2 -> s.grabDepth2
        3 -> s.grabDepth3
        else -> s.grabDepth1
    }
}

fun grabDepthShortName(depth: Int): String {
    val s = LocalizationManager.Strings
    return when (depth) {
        2 -> s.grabDepthShort2
        3 -> s.grabDepthShort3
        else -> s.grabDepthShort1
    }
}

internal fun DashboardViewModel.handleSiteGrabEvent(event: DashboardUiEvent) {
    when (event) {
        DashboardUiEvent.OnGrabPageClicked -> startPageGrab()
        DashboardUiEvent.OnGrabCancelClicked -> stopPageGrab()
        is DashboardUiEvent.OnGrabDepthChanged ->
            _uiState.update { it.copy(siteGrab = it.siteGrab.copy(depth = event.depth.coerceIn(1, 3))) }

        is DashboardUiEvent.OnGrabGroupToggled -> _uiState.update { it.withKindShown(event.folder, event.selected) }

        else -> Unit
    }
}

internal fun DashboardViewModel.cancelPageGrab() {
    siteGrabJob?.cancel()
    siteGrabJob = null
}

internal fun DashboardViewModel.stopPageGrab() {
    val wasRunning = _uiState.value.siteGrab.running
    cancelPageGrab()
    if (!wasRunning) return
    val url = _uiState.value.inputUrl.trim()
    _uiState.update { st ->
        val count = st.linkList.count { it.folder.isNotBlank() }
        st.copy(
            siteGrab = st.siteGrab.copy(
                running = false,
                note = if (count > 0) LocalizationManager.Strings.grabStopped.replace("%1", count.toString()) else ""
            )
        )
    }
    val wanted = _uiState.value.linkList.filter { it.folder.isNotBlank() }.take(SIZE_PROBES)
    if (wanted.isNotEmpty()) siteGrabJob = scope.launch { checkGrabbed(HttpPageFetcher(headersForLink(url)), url, wanted) }
}

internal fun DashboardViewModel.startPageGrab() {
    val state = _uiState.value
    val url = state.inputUrl.trim()
    if (!state.canGrabPage || state.siteGrab.running) return
    com.michelle.raouf.fetch_jet.feature.media_extractor.RefusedSites.reasonFor(url)?.let { reason ->
        // The site will never be served: say so instead of listing files that fail at Download.
        _uiState.update {
            it.copy(
                linkList = emptyList(),
                linkListFolder = "",
                siteGrab = it.siteGrab.copy(pagesRead = 0, note = refusedSiteText(reason), title = "", signInSite = null)
            )
        }
        return
    }
    siteGrabJob?.cancel()
    val known = queueRepository.allTasksFlow.value.flatMap { listOfNotNull(it.url, it.originalUrl) }
        .map { it.trim().lowercase() }.toSet()
    _uiState.update {
        it.copy(
            linkList = emptyList(),
            linkListFolder = "",
            siteGrab = it.siteGrab.copy(running = true, pagesRead = 0, note = "", title = "", hiddenKinds = emptySet(), signInSite = null),
            errorMessage = null
        )
    }
    siteGrabJob = scope.launch {
        val strings = LocalizationManager.Strings
        try {
            val fetcher = HttpPageFetcher(headersForLink(url))
            val result = SiteGrabber(fetcher).grab(
                url,
                GrabOptions(depth = state.siteGrab.depth),
                onProgress = { progress ->
                    _uiState.update { st ->
                        if (!st.siteGrab.running || st.inputUrl.trim() != url) st
                        else {
                            val title = progress.title.ifBlank { st.siteGrab.title }
                            st.copy(
                                siteGrab = st.siteGrab.copy(pagesRead = progress.pagesRead, title = title),
                                linkListFolder = if (st.linkList.isEmpty()) "" else PageLinks.nameOf(url, title)
                            )
                        }
                    }
                },
                onFiles = { batch ->
                    val entries = batch.map { file ->
                        val before = file.url.trim().lowercase() in known
                        LinkListEntry(
                            isSelected = !before,
                            downloadedBefore = before,
                            url = file.url,
                            engine = EngineType.HTTP_DIRECT,
                            fileName = file.name,
                            sizeBytes = file.size,
                            folder = file.folder,
                            sourcePage = file.page
                        )
                    }
                    _uiState.update { st ->
                        if (!st.siteGrab.running || st.inputUrl.trim() != url) st
                        else {
                            val have = st.linkList.mapTo(HashSet()) { it.url }
                            val added = entries.filter { it.url !in have }
                            if (added.isEmpty()) st
                            else st.withGrabbedFiles(added).copy(linkListFolder = PageLinks.nameOf(url, st.siteGrab.title))
                        }
                    }
                }
            )
            _uiState.update {
                if (it.inputUrl.trim() != url) it.copy(siteGrab = it.siteGrab.copy(running = false))
                else it.copy(
                    linkListFolder = if (it.linkList.isEmpty()) "" else PageLinks.nameOf(url, result.title),
                    siteGrab = it.siteGrab.copy(running = false, pagesRead = result.pagesRead, note = grabNote(result), title = result.title)
                )
            }
            val wanted = _uiState.value.linkList.filter { it.folder.isNotBlank() }.take(SIZE_PROBES)
            checkGrabbed(fetcher, url, wanted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.update {
                it.copy(siteGrab = it.siteGrab.copy(
                    running = false,
                    note = DownloadErrorClassifier.inspectionMessage(e.message, strings.grabNothing)
                ))
            }
        }
    }
}

private const val SIZE_PROBES = 150

/**
 * Asks the server about the found files: fills in sizes as they come, then leaves out the files it will not hand
 * over (a sign-in, a refusal, gone) and says why in the note, so they do not fail after Download is pressed.
 */
private suspend fun DashboardViewModel.checkGrabbed(fetcher: PageFetcher, pageUrl: String, wanted: List<LinkListEntry>) {
    if (wanted.isEmpty()) return
    val gate = Semaphore(6)
    val answers = coroutineScope {
        wanted.map { entry ->
            async {
                gate.withPermit {
                    val check = runCatching { fetcher.check(entry.url) }.getOrNull()
                    val size = check?.probe?.size ?: -1L
                    if (size >= 0 && entry.sizeBytes < 0) _uiState.update { st ->
                        if (st.inputUrl.trim() != pageUrl) st
                        else st.copy(linkList = st.linkList.map { if (it.url == entry.url) it.copy(sizeBytes = size) else it })
                    }
                    entry.url to check
                }
            }
        }.awaitAll()
    }
    val unusable = answers.filter { it.second?.unusable == true }
    if (unusable.isEmpty()) return
    val gone = unusable.mapTo(HashSet()) { it.first }
    val needLogin = unusable.filter { it.second?.needsLogin == true }
    val refused = unusable.size - needLogin.size
    val s = LocalizationManager.Strings
    val lines = listOfNotNull(
        s.grabNeedLogin.replace("%1", needLogin.size.toString()).takeIf { needLogin.isNotEmpty() },
        s.grabFilesRefused.replace("%1", refused.toString()).takeIf { refused > 0 },
    )
    val signIn = needLogin.firstOrNull()?.first?.let { signInSiteOf(it) }?.takeIf { it.isNotBlank() }
    _uiState.update { st ->
        if (st.inputUrl.trim() != pageUrl) st
        else {
            val left = st.linkList.filterNot { it.url in gone }
            st.copy(
                linkList = left,
                linkListFolder = if (left.none { it.folder.isNotBlank() }) "" else st.linkListFolder,
                siteGrab = st.siteGrab.copy(
                    note = (listOf(st.siteGrab.note).filter { it.isNotBlank() } + lines).joinToString("\n"),
                    signInSite = signIn
                )
            )
        }
    }
}

internal fun grabNote(result: GrabResult): String {
    val s = LocalizationManager.Strings
    val lines = ArrayList<String>()
    lines.add(
        if (result.files.isEmpty()) s.grabNothing
        else s.grabFound.replace("%1", result.files.size.toString()).replace("%2", result.pagesRead.toString())
    )
    if (result.refused > 0) lines.add(s.grabRefused.replace("%1", result.refused.toString()))
    if (result.needScript > 0) lines.add(s.grabScript.replace("%1", result.needScript.toString()))
    if (result.reachedLimit) lines.add(s.grabLimit)
    return lines.joinToString("\n")
}
