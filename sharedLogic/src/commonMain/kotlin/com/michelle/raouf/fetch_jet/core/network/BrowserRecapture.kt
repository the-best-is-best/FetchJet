package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.core.util.currentEpochMs
import com.michelle.raouf.fetch_jet.feature.http_downloader.httpResourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
object BrowserRecapture {
    class Session internal constructor(
        val id: String,
        val taskId: String,
        val page: String,
        val originalUrl: String,
        internal val inApp: Boolean,
        internal val accept: suspend (Session, String) -> Boolean
    )

    private val current = MutableStateFlow<Session?>(null)
    private val legacyLock = Mutex()
    @kotlin.concurrent.Volatile
    private var lastLegacy: Triple<String, String, Long>? = null
    val state = current.asStateFlow()

    fun arm(taskId: String, page: String, url: String, inApp: Boolean = false, accept: suspend (Session, String) -> Boolean): Session =
        Session(Uuid.random().toString(), taskId, page, url, inApp, accept).also { current.value = it }

    fun active(): Session? = current.value

    fun blocksUnboundRequest(url: String): Boolean =
        active()?.let { matches(it, url, "", "") } == true ||
            lastLegacy?.let { it.second == url && currentEpochMs() < it.third } == true

    fun configuration(paired: Boolean): String {
        val session = if (paired) active()?.takeUnless { it.inApp } else null
        if (session == null) return ""
        return "\"recapture\":" + buildJsonObject {
            put("id", session.id)
            put("page", session.page.substringBefore('?').substringBefore('#'))
            put("resource", session.originalUrl.substringBefore('?').substringBefore('#'))
        } + ","
    }

    fun cancel(taskId: String) {
        current.value?.takeIf { it.taskId == taskId }?.let { current.compareAndSet(it, null) }
    }

    fun claim(session: Session): Boolean =
        current.compareAndSet(session, null)

    suspend fun submit(id: String, url: String, page: String, source: String = ""): Boolean {
        val session = active()?.takeIf { !it.inApp && it.id == id } ?: return false
        if (!matches(session, url, page, source)) return false
        return session.accept(session, url)
    }

    suspend fun submitLegacy(origin: String, request: ExternalDownloadRequest): Boolean? = legacyLock.withLock {
        val session = active()
        val previous = lastLegacy
        if (session == null && previous != null && previous.first == origin && previous.second == request.url &&
            currentEpochMs() < previous.third) return@withLock true
        if (session == null) return@withLock null
        if (session.inApp) return@withLock null
        if (!matches(session, request.url, request.referer, request.sourceUrl)) return@withLock null
        val accepted = submit(session.id, request.url, request.referer, request.sourceUrl)
        if (accepted) lastLegacy = Triple(origin, request.url, currentEpochMs() + 30_000L)
        accepted
    }

    fun offerFromBrowser(url: String, page: String, onResult: (Boolean) -> Unit): Boolean {
        val session = active() ?: return false
        if (session.inApp) return false
        if (!matches(session, url, page, "")) return false
        CoroutineScope(Dispatchers.Default).launch {
            val accepted = submit(session.id, url, page)
            withContext(Dispatchers.Main) { onResult(accepted) }
        }
        return true
    }

    private fun matches(session: Session, url: String, page: String, source: String): Boolean {
        val resource = httpResourceKey(session.originalUrl)
        return sameResource(page, httpResourceKey(session.page)) ||
            sameResource(url, resource) || sameResource(source, resource)
    }

    private fun sameResource(url: String, expected: String): Boolean =
        url.isNotBlank() && expected.isNotBlank() && httpResourceKey(url) == expected
}
