package com.michelle.raouf.fetch_jet.nativeapp.bridge

import com.michelle.raouf.fetch_jet.core.edition.AppFeatures
import com.michelle.raouf.fetch_jet.core.i18n.start.AppLanguage
import com.michelle.raouf.fetch_jet.core.network.BridgePairing
import com.michelle.raouf.fetch_jet.core.network.BrowserHandoff
import com.michelle.raouf.fetch_jet.core.network.BrowserRecapture
import com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge
import com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest
import com.michelle.raouf.fetch_jet.core.network.SiteCookieJar
import com.michelle.raouf.fetch_jet.core.update.APP_VERSION
import com.michelle.raouf.fetch_jet.core.util.MiniJson
import com.michelle.raouf.fetch_jet.core.util.currentEpochMs
import com.michelle.raouf.fetch_jet.core.util.getString
import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import com.michelle.raouf.fetch_jet.feature.automation.AutomationApi
import com.michelle.raouf.fetch_jet.feature.media_extractor.MediaUrls
import com.michelle.raouf.fetch_jet.feature.media_extractor.parseExternalPlaylist
import com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository
import com.michelle.raouf.fetch_jet.nativeapp.Launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val BRIDGE_PORT = 28450

private const val JSON = "application/json; charset=UTF-8"
private const val ALLOWED_HEADERS =
    "Content-Type, X-FetchJet, X-FetchJet-Cookie, X-FetchJet-Referer, X-FetchJet-Token, X-FetchJet-Pairing, X-FetchJet-Ext"
private const val MAX_BODY = 4 * 1024 * 1024
private val KNOWN_PATHS = listOf("/ping", "/inspect", "/config", "/pair", "/add", "/handoff", "/links", "/show", "/download", "/api")

internal fun jsonEscape(text: String): String = buildString {
    for (c in text) {
        when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c)
        }
    }
}

internal fun isAllowedUrl(url: String): Boolean {
    val u = url.trim()
    return !(u.length > 8192 || u.any { it < ' ' }) &&
        (u.startsWith("http://", true) || u.startsWith("https://", true) || u.startsWith("magnet:", true) ||
            com.michelle.raouf.fetch_jet.feature.http_downloader.isFtpLink(u))
}

internal class BridgeServer(
    private val scope: CoroutineScope,
    private val port: Int,
    private val showAndFocus: () -> Unit,
    private val isDark: () -> Boolean = { true },
) {
    private val cacheLock = Mutex()
    private val inspectCache = LinkedHashMap<String, Pair<Long, List<MediaQualityEntry>>>()
    private val inspectGates = HashMap<String, Mutex>()
    private val addsLock = Mutex()
    private val recentAdds = HashMap<String, Long>()
    private val handoffs = BrowserHandoff()
    private var listener: HttpListener? = null

    suspend fun start(): Boolean {
        val created = HttpListener(scope, "127.0.0.1", port, MAX_BODY) { request -> handle(request) }
        val ok = created.start()
        if (ok) {
            listener = created
            BridgePairing.ensureToken()
        }
        println(if (ok) "bridge: listening on 127.0.0.1:$port" else "bridge: not started")
        return ok
    }

    fun stop() {
        listener?.stop()
        listener = null
    }

    private suspend fun cachedInspection(key: String): List<MediaQualityEntry>? = cacheLock.withLock {
        val entry = inspectCache[key] ?: return@withLock null
        if (currentEpochMs() - entry.first < 30 * 60 * 1000L && entry.second.isNotEmpty()) {
            inspectCache.remove(key)
            inspectCache[key] = entry
            entry.second
        } else null
    }

    private suspend fun inspectCached(url: String, headers: Map<String, String> = emptyMap()): List<MediaQualityEntry> {
        val key = MediaUrls.canonical(url)
        cachedInspection(key)?.let { return it }
        val gate = cacheLock.withLock { inspectGates.getOrPut(key) { Mutex() } }
        return try {
            gate.withLock { inspectOnce(key, url, headers) }
        } finally {
            cacheLock.withLock { if (!gate.isLocked && inspectGates[key] === gate) inspectGates.remove(key) }
        }
    }

    private suspend fun inspectOnce(key: String, url: String, headers: Map<String, String>): List<MediaQualityEntry> =
        cachedInspection(key) ?: run {
            val fresh = QueueManagerRepository.getInstance().inspectMediaQualities(url, headers)
            if (fresh.any { !it.formatId.isNullOrBlank() }) cacheLock.withLock {
                inspectCache.remove(key)
                inspectCache[key] = currentEpochMs() to fresh
                while (inspectCache.size > 40) inspectCache.remove(inspectCache.keys.first())
            }
            fresh
        }

    private fun isTrusted(request: HttpRequest): Boolean =
        BridgePairing.isLocalRequest(request.header("Host"), request.header("Origin"))

    private fun reply(
        request: HttpRequest,
        status: Int,
        body: String,
        contentType: String = "text/plain; charset=UTF-8",
        extra: List<Pair<String, String>> = emptyList(),
    ): HttpReply {
        val headers = ArrayList<Pair<String, String>>(extra)
        val origin = request.header("Origin")
        if (origin != null && isTrusted(request)) headers.add("Access-Control-Allow-Origin" to origin)
        return HttpReply(status, body, contentType, headers)
    }

    private fun preflight(request: HttpRequest, methods: String, withHeaders: Boolean = true): HttpReply = reply(
        request,
        204,
        "",
        extra = buildList {
            add("Access-Control-Allow-Methods" to methods)
            if (withHeaders) add("Access-Control-Allow-Headers" to ALLOWED_HEADERS)
        },
    )

    private fun noteBrowser(request: HttpRequest) {
        BridgePairing.noteBrowser(request.header("User-Agent"), currentEpochMs(), request.header("X-FetchJet-Ext"))
    }

    private fun refusal(request: HttpRequest): HttpReply? {
        if (BridgePairing.isPaired(request.header(BridgePairing.TOKEN_HEADER))) {
            noteBrowser(request)
            return null
        }
        return reply(request, 401, "pairing required")
    }

    private fun parseBody(request: HttpRequest): Any? {
        val bytes = request.body ?: return null
        val text = bytes.decodeToString()
        if (text.isBlank()) return null
        return try {
            MiniJson.parse(text)
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun toRequest(item: Map<String, Any?>): ExternalDownloadRequest? {
        val url = item.getString("url")?.trim().orEmpty()
        if (url.isBlank() || !isAllowedUrl(url)) return null
        val audioUrl = com.michelle.raouf.fetch_jet.core.network.validatedBridgeAudioUrl(item.getString("audioUrl")) ?: return null
        fun header(key: String) = item.getString(key)?.trim().orEmpty().take(16 * 1024).filter { it != '\r' && it != '\n' }
        val formatId = item.getString("formatId")?.trim().orEmpty()
        val variant = header("variant")
        val extraHeaders = com.michelle.raouf.fetch_jet.core.network.CapturedHeaders.fromJson(item["headers"])
        val qualities = if (formatId.isNotBlank()) {
            val list = try {
                inspectCached(url, if (variant.isNotBlank()) {
                    ExternalDownloadRequest(url, header("cookie"), header("referer"), header("userAgent"), extraHeaders = extraHeaders).toRequestHeaders()
                } else buildMap {
                    header("cookie").takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
                    header("referer").takeIf { it.isNotBlank() }?.let { put("Referer", it) }
                })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                emptyList()
            }
            val match = com.michelle.raouf.fetch_jet.feature.media_extractor.askedQuality(list, formatId, variant)
            if (match == null) emptyList() else list.map { it.copy(isSelected = it === match) }
        } else emptyList()
        return ExternalDownloadRequest(
            url = url,
            cookie = header("cookie"),
            referer = header("referer"),
            userAgent = header("userAgent"),
            fileName = item.getString("fileName")?.trim().orEmpty().take(255),
            mediaQualities = qualities,
            direct = (item["direct"] as? Boolean) == true,
            openClip = (item["openClip"] as? Boolean) == true,
            review = (item["review"] as? Boolean) == true,
            audioUrl = audioUrl,
            playlist = parseExternalPlaylist(item["playlist"]),
            reading = (item["reading"] as? Map<*, *>)?.let { r ->
                val done = (r["done"] as? Number)?.toInt() ?: return@let null
                val total = (r["total"] as? Number)?.toInt() ?: return@let null
                done.coerceAtLeast(0) to total.coerceAtLeast(0)
            },
            readingFailed = item.getString("readingFailed")?.trim().orEmpty().take(300),
            group = item.getString("group")?.trim().orEmpty().take(150),
            extraHeaders = extraHeaders,
            sourceUrl = header("sourceUrl").takeIf { it.isNotBlank() && isAllowedUrl(it) }.orEmpty(),
            sourceCookie = header("sourceCookie"),
        )
    }

    private fun postGate(request: HttpRequest): HttpReply? {
        if (!isTrusted(request)) return reply(request, 403, "forbidden")
        if (request.method == "OPTIONS") return preflight(request, "POST, OPTIONS")
        if (request.method != "POST") return reply(request, 405, "POST only")
        if (request.header("X-FetchJet").isNullOrBlank()) return reply(request, 403, "missing X-FetchJet header")
        return refusal(request)
    }

    private suspend fun handle(request: HttpRequest): HttpReply {
        val route = KNOWN_PATHS.firstOrNull { request.path == it || (it == "/api" && request.path.startsWith(AutomationApi.PREFIX)) }
            ?: return HttpReply(404, "<h1>404 Not Found</h1>No context found for request", "text/html; charset=UTF-8")
        return when (route) {
            "/ping" -> ping(request)
            "/inspect" -> inspect(request)
            "/config" -> config(request)
            "/pair" -> pair(request)
            "/add" -> add(request)
            "/handoff" -> handoff(request)
            "/links" -> links(request)
            "/show" -> show(request)
            "/api" -> api(request)
            else -> download(request)
        }
    }

    private fun ping(request: HttpRequest): HttpReply {
        if (!isTrusted(request)) return reply(request, 403, "forbidden")
        if (request.method == "OPTIONS") return preflight(request, "GET, OPTIONS", withHeaders = false)
        return reply(request, 200, "PONG")
    }

    private suspend fun inspect(request: HttpRequest): HttpReply {
        if (!isTrusted(request)) return reply(request, 403, "forbidden")
        if (request.method == "OPTIONS") return preflight(request, "GET, OPTIONS")
        if (request.header("X-FetchJet").isNullOrBlank()) return reply(request, 403, "missing X-FetchJet header")
        refusal(request)?.let { return it }
        return try {
            val target = request.queryValues()["url"].orEmpty()
            if (target.isBlank() || !isAllowedUrl(target)) {
                return reply(request, 400, """{"error":"Missing or unsupported url parameter"}""", JSON)
            }
            fun header(name: String) = request.header(name)?.trim().orEmpty().take(16 * 1024).filter { it != '\r' && it != '\n' }
            val headers = buildMap {
                header("X-FetchJet-Cookie").takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
                header("X-FetchJet-Referer").takeIf { it.isNotBlank() }?.let { put("Referer", it) }
            }
            SiteCookieJar.remember(target, headers)
            val qualities = inspectCached(target, headers)
            val json = qualities.joinToString(",", "[", "]") { q ->
                """{"index":${q.index},"quality":"${jsonEscape(q.qualityLabel)}","format":"${jsonEscape(q.format)}",""" +
                    """"size":${q.size},"directUrl":"${jsonEscape(q.directUrl)}","title":"${jsonEscape(q.videoTitle ?: "")}",""" +
                    """"formatId":"${jsonEscape(q.formatId ?: "")}","duration":${q.durationSeconds}}"""
            }
            reply(request, 200, json, JSON)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            reply(request, 500, """{"error":"${jsonEscape(e.message ?: "Failed to inspect")}"}""", JSON)
        }
    }

    private fun config(request: HttpRequest): HttpReply {
        if (!isTrusted(request)) return reply(request, 403, "forbidden")
        if (request.method == "OPTIONS") return preflight(request, "GET, OPTIONS")
        val paired = BridgePairing.isPaired(request.header(BridgePairing.TOKEN_HEADER))
        if (paired || BridgePairing.isExtensionOrigin(request.header("Origin")) || !request.header("X-FetchJet-Ext").isNullOrBlank()) {
            noteBrowser(request)
        }
        val json = """{"app":"FetchJet","version":"${jsonEscape(APP_VERSION)}","bridge":2,""" +
            """"mediaExtractor":${AppFeatures.mediaExtractor},"torrent":${AppFeatures.torrent},""" +
            """"language":"${jsonEscape(AppLanguage.current.value)}","theme":"${if (isDark()) "dark" else "light"}",""" +
            """"pairing":true,"pairedMerge":true,"coursePlaylist":true,"hlsPick":true,"paired":$paired,""" +
            BrowserRecapture.configuration(paired) +
            """"handoffInstance":"${handoffs.instance}","endpoints":["/ping","/config","/pair","/add","/handoff","/links","/download","/inspect"]}"""
        return reply(request, 200, json, JSON)
    }

    private suspend fun pair(request: HttpRequest): HttpReply {
        if (!isTrusted(request)) return reply(request, 403, "forbidden")
        if (request.method == "OPTIONS") return preflight(request, "POST, OPTIONS")
        val origin = request.header("Origin")
        if (request.method != "POST" || request.header("X-FetchJet").isNullOrBlank() ||
            origin == null || !BridgePairing.isExtensionOrigin(origin)
        ) return reply(request, 403, "forbidden")
        val allowed = withContext(Dispatchers.Main) { BridgePairing.ask(origin, onShown = showAndFocus) }
        if (!allowed) return reply(request, 403, "refused")
        noteBrowser(request)
        return reply(request, 200, """{"token":"${BridgePairing.token}"}""", JSON)
    }

    private suspend fun add(request: HttpRequest): HttpReply {
        postGate(request)?.let { return it }
        @Suppress("UNCHECKED_CAST")
        val item = parseBody(request) as? Map<String, Any?>
        val wanted = item?.let { toRequest(it) }
            ?: return reply(request, 400, """{"error":"missing or unsupported url"}""", JSON)
        val origin = request.header("Origin")
        if (origin != null && BridgePairing.isExtensionOrigin(origin) &&
            BridgePairing.isPaired(request.header(BridgePairing.TOKEN_HEADER))) {
            withContext(Dispatchers.Main) {
                BrowserRecapture.submitLegacy(origin, wanted)?.also { if (it) showAndFocus() }
            }?.let { accepted ->
                return if (accepted) reply(request, 200, """{"ok":true}""", JSON)
                else reply(request, 409, "replacement did not match")
            }
        }
        if (BrowserRecapture.active() != null) return reply(request, 409, "waiting for a replacement link")
        if (!item.getString("formatId").isNullOrBlank() && wanted.mediaQualities.isEmpty()) {
            return reply(request, 409, """{"error":"quality not available any more, inspect again"}""", JSON)
        }
        val key = wanted.url + "|" + (item.getString("formatId") ?: "") + "|" + (item.getString("variant") ?: "") + "|" + wanted.openClip + "|" + wanted.review + "|" + wanted.reading + "|" +
            wanted.readingFailed + "|" + (wanted.playlist?.entries?.size ?: 0)
        val now = currentEpochMs()
        val repeat = addsLock.withLock {
            recentAdds.entries.removeAll { now - it.value > 5_000 }
            if (recentAdds.containsKey(key)) true else {
                recentAdds[key] = now
                false
            }
        }
        withContext(Dispatchers.Main) {
            if (!repeat) ExternalDownloadBridge.dispatch(wanted)
            showAndFocus()
        }
        return reply(request, 200, """{"ok":true}""", JSON)
    }

    private suspend fun handoff(request: HttpRequest): HttpReply {
        postGate(request)?.let { return it }
        val origin = request.header("Origin") ?: return reply(request, 403, "forbidden")
        if (!BridgePairing.isExtensionOrigin(origin) || !BridgePairing.isPaired(request.header(BridgePairing.TOKEN_HEADER))) {
            return reply(request, 401, "pairing required")
        }
        @Suppress("UNCHECKED_CAST")
        val body = parseBody(request) as? Map<String, Any?> ?: return reply(request, 400, "invalid handoff")
        @Suppress("UNCHECKED_CAST")
        val item = body["request"] as? Map<String, Any?>
        val wanted = if (body["action"] == "submit" && item != null) toRequest(item) else null
        var dispatched = false
        val state = withContext(Dispatchers.Main) {
            handoffs.decide(origin, body) {
                if (wanted == null) return@decide false
                val recapture = body["recapture"] as? String
                if (recapture != null) {
                    dispatched = BrowserRecapture.submit(recapture, wanted.url, wanted.referer, wanted.sourceUrl)
                    return@decide dispatched
                }
                BrowserRecapture.submitLegacy(origin, wanted)?.let {
                    dispatched = it
                    return@decide it
                }
                ExternalDownloadBridge.dispatch(wanted)
                dispatched = true
                true
            }
        }
        if (dispatched) withContext(Dispatchers.Main) { showAndFocus() }
        return reply(request, 200, """{"state":"$state"}""", JSON)
    }

    private suspend fun links(request: HttpRequest): HttpReply {
        postGate(request)?.let { return it }
        @Suppress("UNCHECKED_CAST")
        val items: List<Any?> = when (val body = parseBody(request)) {
            is List<*> -> body
            is Map<*, *> -> (body as Map<String, Any?>)["links"] as? List<Any?> ?: emptyList()
            else -> emptyList()
        }
        val requests = ArrayList<ExternalDownloadRequest>()
        for (entry in items) {
            @Suppress("UNCHECKED_CAST")
            val wanted = (entry as? Map<String, Any?>)?.let { toRequest(it) } ?: continue
            requests.add(wanted)
        }
        val distinct = requests.distinctBy { it.url }.take(500)
        if (distinct.isEmpty()) return reply(request, 400, """{"error":"no usable links"}""", JSON)
        withContext(Dispatchers.Main) {
            ExternalDownloadBridge.dispatchBatch(distinct)
            showAndFocus()
        }
        return reply(request, 200, """{"ok":true,"accepted":${distinct.size}}""", JSON)
    }

    private suspend fun show(request: HttpRequest): HttpReply {
        if (!isTrusted(request)) return reply(request, 403, "forbidden")
        if (request.header("X-FetchJet").isNullOrBlank()) return reply(request, 403, "missing X-FetchJet header")
        refusal(request)?.let { return it }
        withContext(Dispatchers.Main) { showAndFocus() }
        return reply(request, 200, "OK")
    }

    private suspend fun api(request: HttpRequest): HttpReply {
        if (!isTrusted(request)) return reply(request, 403, "forbidden")
        val answer = AutomationApi.handle(
            request.method,
            request.path,
            request.header("Origin") != null,
            !request.header("X-FetchJet").isNullOrBlank(),
            request.header(BridgePairing.TOKEN_HEADER),
            request.queryValues(),
        )
        return reply(request, answer.code, answer.body, JSON)
    }

    private suspend fun download(request: HttpRequest): HttpReply {
        if (!isTrusted(request)) return reply(request, 403, "forbidden")
        if (request.method == "OPTIONS") return preflight(request, "GET, OPTIONS")
        if (request.header("X-FetchJet").isNullOrBlank()) return reply(request, 403, "missing X-FetchJet header")
        refusal(request)?.let { return it }
        val values = request.queryValues()
        if (values["cli"] == "1") {
            if (request.header("Origin") != null) return reply(request, 403, "forbidden")
            val command = Launch.commandFromQuery(values) ?: return reply(request, 400, "unsupported url")
            scope.launch { Launch.run(command) }
            return reply(request, 200, "OK")
        }
        val url = values["url"].orEmpty()
        if (url.isBlank() || !isAllowedUrl(url)) return reply(request, 400, "unsupported url")
        val cookie = request.header("X-FetchJet-Cookie")?.trim().orEmpty().take(16 * 1024).filter { it != '\r' && it != '\n' }
        withContext(Dispatchers.Main) {
            ExternalDownloadBridge.dispatch(url, cookie)
            showAndFocus()
        }
        return reply(request, 200, "OK")
    }
}
