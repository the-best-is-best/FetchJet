package com.michelle.raouf.fetch_jet

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.michelle.raouf.fetch_jet.core.edition.AppFeatures
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.network.BridgePairing
import com.michelle.raouf.fetch_jet.core.network.BrowserHandoff
import com.michelle.raouf.fetch_jet.core.network.BrowserRecapture
import com.michelle.raouf.fetch_jet.feature.automation.AutomationApi
import com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge
import com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest
import com.michelle.raouf.fetch_jet.core.util.MiniJson
import com.michelle.raouf.fetch_jet.core.util.getString
import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The same local bridge as the desktop app (127.0.0.1:28450), so the FetchJet extension in
 * Firefox for Android can hand links to this app: /ping, /config, /inspect, /add, /links,
 * /download, /show. Only loopback connections are accepted, and the same checks apply: a
 * loopback Host header, an extension Origin when one is sent, and the X-FetchJet header on
 * every call that does something.
 *
 * The server lives as long as the app process: while FetchJet is open, in the background,
 * or downloading (foreground service).
 */
object ExtensionBridgeServer {
    private val PORT = if (BuildConfig.DEBUG) 28470 else 28450
    private const val MAX_BODY = 4 * 1024 * 1024
    private val TOKEN_PATHS = setOf("/inspect", "/add", "/handoff", "/links", "/download", "/show")
    private val handoffs = BrowserHandoff()
    private const val MAX_CONNECTIONS = 40
    private const val MAX_HEADERS = 100

    @Volatile
    private var started = false
    private lateinit var appContext: Context
    private val main = Handler(Looper.getMainLooper())
    private val pool = ThreadPoolExecutor(0, MAX_CONNECTIONS, 30L, TimeUnit.SECONDS, SynchronousQueue()) { r ->
        Thread(r, "fetchjet-bridge").apply {
            isDaemon = true
        }
    }

    @Synchronized
    fun start(context: Context) {
        if (started) return
        started = true
        appContext = context.applicationContext
        Thread({
            while (true) {
                try {
                    ServerSocket().use { server ->
                        server.reuseAddress = true
                        server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT))
                        println("ExtensionBridgeServer: listening on 127.0.0.1:$PORT")
                        while (true) {
                            val socket = server.accept()
                            try {
                                pool.execute { handle(socket) }
                            } catch (_: RejectedExecutionException) {
                                try {
                                    socket.close()
                                } catch (_: Exception) {
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    println("ExtensionBridgeServer: not listening (${e.message}), another FetchJet copy may hold the port; trying again in 5 s")
                    try {
                        Thread.sleep(5_000)
                    } catch (_: InterruptedException) {
                        return@Thread
                    }
                }
            }
        }, "fetchjet-bridge-accept").apply { isDaemon = true }.start()
    }

    // ---- HTTP plumbing ------------------------------------------------------------------

    private class Req(
        val method: String,
        val path: String,
        val query: String,
        val headers: Map<String, String>,
        val body: ByteArray
    ) {
        fun header(name: String) = headers[name.lowercase()]
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 30_000
                val input = BufferedInputStream(s.getInputStream())
                val req = readRequest(input) ?: return
                route(req, s.getOutputStream())
            } catch (_: Exception) {
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c == -1) return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            if (c == '\n'.code) return buf.toString("ISO-8859-1").trimEnd('\r')
            if (buf.size() > 16 * 1024) return null
            buf.write(c)
        }
    }

    private fun readRequest(input: InputStream): Req? {
        val first = readLine(input) ?: return null
        val parts = first.split(" ")
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        var count = 0
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            if (++count > MAX_HEADERS) return null
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] =
                line.substring(i + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        if (len > MAX_BODY) return null
        val body = ByteArray(len.coerceAtLeast(0))
        var read = 0
        while (read < body.size) {
            val n = input.read(body, read, body.size - read)
            if (n < 0) break
            read += n
        }
        val target = parts[1]
        return Req(
            method = parts[0].uppercase(),
            path = target.substringBefore('?'),
            query = target.substringAfter('?', ""),
            headers = headers,
            body = body
        )
    }

    private fun trusted(r: Req): Boolean = BridgePairing.isLocalRequest(r.header("Host"), r.header("Origin"))

    private fun reply(
        out: OutputStream,
        r: Req,
        status: Int,
        body: String,
        contentType: String = "text/plain; charset=UTF-8",
        extra: Map<String, String> = emptyMap()
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"; 204 -> "No Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"
            404 -> "Not Found"; 405 -> "Method Not Allowed"; 409 -> "Conflict"; else -> "Error"
        }
        val sb = StringBuilder("HTTP/1.1 $status $reason\r\n")
        sb.append("Content-Type: $contentType\r\n")
        r.header("Origin")
            ?.let { if (trusted(r)) sb.append("Access-Control-Allow-Origin: $it\r\n") }
        extra.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        sb.append("Content-Length: ${if (status == 204) 0 else bytes.size}\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (status != 204) out.write(bytes)
        out.flush()
    }

    private fun preflight(out: OutputStream, r: Req, methods: String) =
        reply(
            out, r, 204, "", extra = mapOf(
                "Access-Control-Allow-Methods" to methods,
                "Access-Control-Allow-Headers" to "Content-Type, X-FetchJet, X-FetchJet-Cookie, X-FetchJet-Referer, X-FetchJet-Token, X-FetchJet-Pairing, X-FetchJet-Ext"
            )
        )

    private fun queryParam(q: String, key: String): String? =
        q.split("&").firstNotNullOfOrNull { p ->
            val kv = p.split("=", limit = 2)
            if (kv.size == 2 && kv[0] == key) try {
                URLDecoder.decode(kv[1], "UTF-8")
            } catch (_: Exception) {
                kv[1]
            } else null
        }

    private fun isAllowedUrl(url: String): Boolean {
        val u = url.trim()
        return !(u.length > 8192 || u.any { it < ' ' }) &&
                (u.startsWith("http://", true) || u.startsWith(
                    "https://",
                    true
                ) || u.startsWith("magnet:", true) ||
                        com.michelle.raouf.fetch_jet.feature.http_downloader.isFtpLink(u))
    }

    private fun appIsDark(): Boolean = when (com.michelle.raouf.fetch_jet.core.settings.AppSettingsRepository().loadSettings().themeMode) {
        "light" -> false
        "dark" -> true
        else -> (appContext.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    private fun json(s: String): String = buildString {
        for (c in s) when (c) {
            '\\' -> append("\\\\"); '"' -> append("\\\""); '\n' -> append("\\n")
            '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
        }
    }

    // ---- inspection cache (same as desktop) ------------------------------------------------

    private class InspectGate {
        var users = 1
    }

    private val inspectGates = HashMap<String, InspectGate>()

    /** /add requests seen in the last seconds (a tap reaching us twice must not start twice). */
    private val recentAdds = HashMap<String, Long>()
    private val inspectCache =
        object : LinkedHashMap<String, Pair<Long, List<MediaQualityEntry>>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<MediaQualityEntry>>>?) =
                size > 40
        }

    private fun inspectCached(
        url: String,
        requestHeaders: Map<String, String> = emptyMap()
    ): List<MediaQualityEntry> {
        val key = com.michelle.raouf.fetch_jet.feature.media_extractor.MediaUrls.canonical(url)
        fun cached(): List<MediaQualityEntry>? = synchronized(inspectCache) {
            inspectCache[key]?.let { (at, list) ->
                if (System.currentTimeMillis() - at < 30 * 60 * 1000L && list.isNotEmpty()) list else null
            }
        }
        cached()?.let { return it }
        // The popup asks for the same video in two spellings at once: the second waits for
        // the first instead of running yt-dlp twice.
        val gate = synchronized(inspectGates) {
            inspectGates[key]?.also { it.users++ } ?: InspectGate().also { inspectGates[key] = it }
        }
        try {
            return synchronized(gate) { inspectOnce(key, url, requestHeaders, ::cached) }
        } finally {
            synchronized(inspectGates) {
                gate.users--
                if (gate.users <= 0 && inspectGates[key] === gate) inspectGates.remove(key)
            }
        }
    }

    private fun inspectOnce(
        key: String,
        url: String,
        requestHeaders: Map<String, String>,
        cached: () -> List<MediaQualityEntry>?
    ): List<MediaQualityEntry> {
        run {
            cached()?.let { return it }
            val readingKey = "inspect-" + key.hashCode()
            com.michelle.raouf.fetch_jet.core.notification.BackgroundReading.begin(
                readingKey, "FetchJet", LocalizationManager.Strings.inspectingVideoQualities
            )
            val fresh = try {
                runBlocking {
                    com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository.getInstance()
                        .inspectMediaQualities(url, requestHeaders)
                }
            } finally {
                com.michelle.raouf.fetch_jet.core.notification.BackgroundReading.end(readingKey)
            }
            if (fresh.isNotEmpty()) synchronized(inspectCache) {
                inspectCache[key] = System.currentTimeMillis() to fresh
            }
            return fresh
        }
    }

    // ---- routes -----------------------------------------------------------------------------

    /** The app's token ([BridgePairing]); anything else (another app on the phone) gets 401. */
    private fun authorized(r: Req): Boolean {
        if (BridgePairing.isPaired(r.header(BridgePairing.TOKEN_HEADER))) {
            BridgePairing.noteBrowser(r.header("User-Agent"), System.currentTimeMillis(), r.header("X-FetchJet-Ext"))
            return true
        }
        return false
    }

    private fun route(r: Req, out: OutputStream) {
        if (!trusted(r)) return reply(out, r, 403, "forbidden")
        val isOptions = r.method == "OPTIONS"
        if (!isOptions && r.path in TOKEN_PATHS && !authorized(r)) {
            return reply(out, r, 401, "pairing required")
        }
        when (r.path) {
            "/pair" -> {
                if (isOptions) return preflight(out, r, "POST, OPTIONS")
                val origin = r.header("Origin")
                if (r.method != "POST" || r.header("X-FetchJet").isNullOrBlank() ||
                    origin == null || !BridgePairing.isExtensionOrigin(origin)
                ) return reply(out, r, 403, "forbidden")
                val allowed = runBlocking { BridgePairing.ask(origin) { deliver(toast = false) {} } }
                if (allowed) BridgePairing.noteBrowser(r.header("User-Agent"), System.currentTimeMillis(), r.header("X-FetchJet-Ext"))
                if (allowed) reply(
                    out, r, 200, """{"token":"${BridgePairing.token}"}""",
                    "application/json; charset=UTF-8"
                ) else reply(out, r, 403, "refused")
            }

            "/ping" -> if (isOptions) preflight(out, r, "GET, OPTIONS") else reply(
                out,
                r,
                200,
                "PONG"
            )

            "/config" -> if (isOptions) preflight(out, r, "GET, OPTIONS") else {
                val paired = BridgePairing.isPaired(r.header(BridgePairing.TOKEN_HEADER))
                if (paired ||
                    BridgePairing.isExtensionOrigin(r.header("Origin")) ||
                    !r.header("X-FetchJet-Ext").isNullOrBlank()
                ) {
                    BridgePairing.noteBrowser(r.header("User-Agent"), System.currentTimeMillis(), r.header("X-FetchJet-Ext"))
                }
                val version = try {
                    appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
                        ?: "dev"
                } catch (_: Exception) {
                    "dev"
                }
                reply(
                    out, r, 200,
                    """{"app":"FetchJet","platform":"android","version":"${json(version)}","bridge":2,""" +
                            """"mediaExtractor":${AppFeatures.mediaExtractor},"torrent":${AppFeatures.torrent},""" +
                            """"language":"${json(com.michelle.raouf.fetch_jet.core.i18n.start.AppLanguage.current.value)}","theme":"${if (appIsDark()) "dark" else "light"}",""" +
                            """"pairing":true,"pairedMerge":true,"coursePlaylist":true,"hlsPick":true,"paired":$paired,""" +
                            BrowserRecapture.configuration(paired) +
                            """"handoffInstance":"${handoffs.instance}","endpoints":["/ping","/config","/pair","/add","/handoff","/links","/download","/inspect"]}""",
                    "application/json; charset=UTF-8"
                )
            }

            "/inspect" -> {
                if (isOptions) return preflight(out, r, "GET, OPTIONS")
                if (r.header("X-FetchJet").isNullOrBlank()) return reply(
                    out,
                    r,
                    403,
                    "missing X-FetchJet header"
                )
                val url = queryParam(r.query, "url").orEmpty()
                if (url.isBlank() || !isAllowedUrl(url)) {
                    return reply(
                        out,
                        r,
                        400,
                        """{"error":"Missing or unsupported url parameter"}""",
                        "application/json; charset=UTF-8"
                    )
                }
                try {
                    val headers = buildMap {
                        r.header("X-FetchJet-Cookie")?.takeIf { it.isNotBlank() }
                            ?.let { put("Cookie", it) }
                        r.header("X-FetchJet-Referer")?.takeIf { it.isNotBlank() }
                            ?.let { put("Referer", it) }
                    }
                    com.michelle.raouf.fetch_jet.core.network.SiteCookieJar.remember(
                        url, headers
                    )
                    val list = inspectCached(url, headers).joinToString(",", "[", "]") { q ->
                        """{"index":${q.index},"quality":"${json(q.qualityLabel)}","format":"${
                            json(
                                q.format
                            )
                        }",""" +
                                """"size":${q.size},"directUrl":"${json(q.directUrl)}","title":"${
                                    json(
                                        q.videoTitle ?: ""
                                    )
                                }",""" +
                                """"formatId":"${json(q.formatId ?: "")}","duration":${q.durationSeconds}}"""
                    }
                    reply(out, r, 200, list, "application/json; charset=UTF-8")
                } catch (e: Exception) {
                    reply(
                        out,
                        r,
                        500,
                        """{"error":"${json(e.message ?: "Failed to inspect")}"}""",
                        "application/json; charset=UTF-8"
                    )
                }
            }

            "/handoff" -> {
                if (isOptions) return preflight(out, r, "POST, OPTIONS")
                if (r.method != "POST") return reply(out, r, 405, "POST only")
                val origin = r.header("Origin") ?: return reply(out, r, 403, "forbidden")
                if (!BridgePairing.isExtensionOrigin(origin) || r.header("X-FetchJet").isNullOrBlank()) {
                    return reply(out, r, 403, "forbidden")
                }
                @Suppress("UNCHECKED_CAST")
                val body = runCatching { MiniJson.parse(r.body.toString(Charsets.UTF_8)) }.getOrNull() as? Map<String, Any?>
                    ?: return reply(out, r, 400, "invalid handoff")
                val state = runBlocking {
                    handoffs.decide(origin, body) {
                        @Suppress("UNCHECKED_CAST")
                        val item = body["request"] as? Map<String, Any?> ?: return@decide false
                        val wanted = item.toRequest() ?: return@decide false
                        val recapture = body["recapture"] as? String
                        if (recapture != null) {
                            val accepted = BrowserRecapture.submit(recapture, wanted.url, wanted.referer, wanted.sourceUrl)
                            if (accepted) deliver(toast = false) {}
                            return@decide accepted
                        }
                        BrowserRecapture.submitLegacy(origin, wanted)?.let {
                            if (it) deliver(toast = false) {}
                            return@decide it
                        }
                        deliver { ExternalDownloadBridge.dispatch(wanted) }
                    }
                }
                reply(out, r, 200, """{"state":"$state"}""", "application/json; charset=UTF-8")
            }

            "/add", "/links" -> {
                if (isOptions) return preflight(out, r, "POST, OPTIONS")
                if (r.method != "POST") return reply(out, r, 405, "POST only")
                if (r.header("X-FetchJet").isNullOrBlank()) return reply(
                    out,
                    r,
                    403,
                    "missing X-FetchJet header"
                )
                val body = try {
                    MiniJson.parse(r.body.toString(Charsets.UTF_8))
                } catch (_: Exception) {
                    null
                }
                if (r.path == "/add") {
                    @Suppress("UNCHECKED_CAST")
                    val obj = body as? Map<String, Any?>
                    val req = obj?.toRequest()
                        ?: return reply(
                            out,
                            r,
                            400,
                            """{"error":"missing or unsupported url"}""",
                            "application/json; charset=UTF-8"
                        )
                    val origin = r.header("Origin")
                    if (origin != null && BridgePairing.isExtensionOrigin(origin)) {
                        val accepted = runBlocking { BrowserRecapture.submitLegacy(origin, req) }
                        if (accepted != null) {
                            if (accepted) deliver(toast = false) {}
                            return if (accepted) reply(out, r, 200, """{"ok":true}""", "application/json; charset=UTF-8")
                            else reply(out, r, 409, "replacement did not match")
                        }
                    }
                    if (BrowserRecapture.active() != null) return reply(out, r, 409, "waiting for a replacement link")
                    if (!obj.getString("formatId")
                            .isNullOrBlank() && req.mediaQualities.isEmpty()
                    ) {
                        return reply(
                            out,
                            r,
                            409,
                            """{"error":"quality not available any more, inspect again"}""",
                            "application/json; charset=UTF-8"
                        )
                    }
                    val dedupeKey =
                        req.url + "|" + (obj.getString("formatId")
                            ?: "") + "|" + (obj.getString("variant") ?: "") + "|" + req.openClip + "|" + req.review + "|" + req.reading + "|" + req.readingFailed + "|" + (req.playlist?.entries?.size
                            ?: 0)
                    val now = System.currentTimeMillis()
                    val repeat = synchronized(recentAdds) {
                        recentAdds.entries.removeAll { now - it.value > 5_000 }
                        if (recentAdds.containsKey(dedupeKey)) true else {
                            recentAdds[dedupeKey] = now; false
                        }
                    }
                    val reading = req.reading
                    if (repeat) Unit
                    else if (reading != null) main.post {
                        // The browser reads the course page by page: opening FetchJet over it
                        // sends the browser to the background, where Android slows its page
                        // down (a minute per 12 lectures). Count quietly, open with the list.
                        ExternalDownloadBridge.dispatch(req)
                        showReadingProgress(reading.first, reading.second)
                    } else deliver {
                        if (req.playlist != null || req.readingFailed.isNotBlank()) endReadingProgress()
                        ExternalDownloadBridge.dispatch(req)
                    }
                    reply(out, r, 200, """{"ok":true}""", "application/json; charset=UTF-8")
                } else {
                    @Suppress("UNCHECKED_CAST")
                    val items: List<Any?> = when (body) {
                        is List<*> -> body
                        is Map<*, *> -> (body as Map<String, Any?>)["links"] as? List<Any?>
                            ?: emptyList()

                        else -> emptyList()
                    }

                    @Suppress("UNCHECKED_CAST")
                    val reqs = items.mapNotNull { (it as? Map<String, Any?>)?.toRequest() }
                        .distinctBy { it.url }.take(500)
                    if (reqs.isEmpty()) return reply(
                        out,
                        r,
                        400,
                        """{"error":"no usable links"}""",
                        "application/json; charset=UTF-8"
                    )
                    deliver { ExternalDownloadBridge.dispatchBatch(reqs) }
                    reply(
                        out,
                        r,
                        200,
                        """{"ok":true,"accepted":${reqs.size}}""",
                        "application/json; charset=UTF-8"
                    )
                }
            }

            "/download" -> {
                if (isOptions) return preflight(out, r, "GET, OPTIONS")
                if (r.header("X-FetchJet").isNullOrBlank()) return reply(
                    out,
                    r,
                    403,
                    "missing X-FetchJet header"
                )
                val url = queryParam(r.query, "url").orEmpty()
                if (url.isBlank() || !isAllowedUrl(url)) return reply(
                    out,
                    r,
                    400,
                    "unsupported url"
                )
                val cookie = r.header("X-FetchJet-Cookie")?.trim().orEmpty().take(16 * 1024)
                    .filter { it != '\r' && it != '\n' }
                deliver { ExternalDownloadBridge.dispatch(url, cookie) }
                reply(out, r, 200, "OK")
            }

            "/show" -> {
                if (r.header("X-FetchJet").isNullOrBlank()) return reply(
                    out,
                    r,
                    403,
                    "missing X-FetchJet header"
                )
                deliver {}
                reply(out, r, 200, "OK")
            }

            "/api/status", "/api/pause", "/api/start", "/api/remove", "/api/delete", "/api/automation" -> {
                val values = HashMap<String, String>()
                for (key in listOf("id", "ids", "on")) queryParam(r.query, key)?.let { values[key] = it }
                val answer = runBlocking {
                    AutomationApi.handle(
                        r.method,
                        r.path,
                        r.header("Origin") != null,
                        !r.header("X-FetchJet").isNullOrBlank(),
                        r.header(BridgePairing.TOKEN_HEADER),
                        values,
                    )
                }
                reply(out, r, answer.code, answer.body, "application/json; charset=UTF-8")
            }

            else -> reply(out, r, 404, "not found")
        }
    }

    private fun Map<String, Any?>.toRequest(): ExternalDownloadRequest? {
        val url = getString("url")?.trim().orEmpty()
        if (url.isBlank() || !isAllowedUrl(url)) return null
        val audioUrl = com.michelle.raouf.fetch_jet.core.network.validatedBridgeAudioUrl(getString("audioUrl")) ?: return null
        fun hdr(key: String) =
            getString(key)?.trim().orEmpty().take(16 * 1024).filter { it != '\r' && it != '\n' }

        val formatId = getString("formatId")?.trim().orEmpty()
        val variant = hdr("variant")
        val extraHeaders = com.michelle.raouf.fetch_jet.core.network.CapturedHeaders.fromJson(this["headers"])
        val qualities = if (formatId.isNotBlank()) {
            val list = try {
                inspectCached(url, if (variant.isNotBlank()) {
                    ExternalDownloadRequest(url, hdr("cookie"), hdr("referer"), hdr("userAgent"), extraHeaders = extraHeaders).toRequestHeaders()
                } else buildMap {
                    hdr("cookie").takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
                    hdr("referer").takeIf { it.isNotBlank() }?.let { put("Referer", it) }
                })
            } catch (_: Exception) {
                emptyList()
            }
            val match = com.michelle.raouf.fetch_jet.feature.media_extractor.askedQuality(list, formatId, variant)
            if (match == null) emptyList() else list.map { it.copy(isSelected = it === match) }
        } else emptyList()
        return ExternalDownloadRequest(
            url = url,
            cookie = hdr("cookie"),
            referer = hdr("referer"),
            userAgent = hdr("userAgent"),
            fileName = getString("fileName")?.trim().orEmpty().take(255),
            mediaQualities = qualities,
            direct = (this["direct"] as? Boolean) == true,
            openClip = (this["openClip"] as? Boolean) == true,
            review = (this["review"] as? Boolean) == true,
            audioUrl = audioUrl,
            playlist = com.michelle.raouf.fetch_jet.feature.media_extractor.parseExternalPlaylist(
                this["playlist"]
            ),
            reading = (this["reading"] as? Map<*, *>)?.let { r ->
                val done = (r["done"] as? Number)?.toInt() ?: return@let null
                val total = (r["total"] as? Number)?.toInt() ?: return@let null
                done.coerceAtLeast(0) to total.coerceAtLeast(0)
            },
            readingFailed = getString("readingFailed")?.trim().orEmpty().take(300),
            group = getString("group")?.trim().orEmpty().take(150),
            extraHeaders = extraHeaders,
            sourceUrl = hdr("sourceUrl").takeIf { it.isNotBlank() && isAllowedUrl(it) }.orEmpty(),
            sourceCookie = hdr("sourceCookie")
        )
    }

    /**
     * Hands the request to the app on the main thread and brings FetchJet forward. Android
     * may refuse to start an activity from the background (Android 10+); the toast then tells
     * the user the link is waiting in FetchJet.
     */
    private fun deliver(toast: Boolean = true, action: () -> Unit): Boolean {
        return main.post {
            action()
            val open = Intent(appContext, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            // Android 10+ blocks opening a screen from the background unless the app may
            // "display over other apps" (Settings > Browser extension > Pop up). Otherwise a
            // notification brings the user over.
            val canPopUp = android.os.Build.VERSION.SDK_INT < 29 ||
                    android.provider.Settings.canDrawOverlays(appContext)
            if (canPopUp) {
                try {
                    appContext.startActivity(open)
                } catch (_: Exception) {
                }
                if (toast) Toast.makeText(
                    appContext,
                    LocalizationManager.Strings.sysSentToFetchJet,
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                showOpenNotification(open)
                if (toast) com.michelle.raouf.fetch_jet.core.browser.PopUpAsk.linkWaited()
            }
        }
    }

    private fun showOpenNotification(open: Intent) {
        try {
            val nm =
                appContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    android.app.NotificationChannel(
                        LINK_CHANNEL, LocalizationManager.Strings.sysLinksChannelName,
                        android.app.NotificationManager.IMPORTANCE_HIGH
                    ).apply { description = LocalizationManager.Strings.sysLinksChannelDescription }
                )
            }
            val pi = android.app.PendingIntent.getActivity(
                appContext, 7001, open,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            val n = androidx.core.app.NotificationCompat.Builder(appContext, LINK_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(LocalizationManager.Strings.sysLinkReceivedTitle)
                .setContentText(LocalizationManager.Strings.sysLinkReceivedText)
                .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
                .setCategory(androidx.core.app.NotificationCompat.CATEGORY_RECOMMENDATION)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(7001, n)
        } catch (_: Exception) {
        }
    }

    private const val LINK_CHANNEL = "fetchjet_links"
    private const val READING_ID = 7002
    private var lastReadingToastMs = 0L

    /**
     * "Reading the course lectures: 48 / 172" while the browser reads a course: a toast over
     * the browser (at most every 2.5 s, toasts queue up) and a quiet notification with a bar.
     */
    private fun showReadingProgress(done: Int, total: Int) {
        if (total <= 0) return
        val text = LocalizationManager.Strings.readingCourseLectures(done, total)
        val now = System.currentTimeMillis()
        if (done == 0 || now - lastReadingToastMs >= 2_500L) {
            lastReadingToastMs = now
            Toast.makeText(appContext, text, Toast.LENGTH_SHORT).show()
        }
        try {
            val n = androidx.core.app.NotificationCompat.Builder(
                appContext,
                com.michelle.raouf.fetch_jet.core.notification.DownloadNotificationManager.CHANNEL_ID
            )
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(text)
                .setContentText(LocalizationManager.Strings.readingCourseLecturesHint)
                .setProgress(total, done, false)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setSilent(true)
                .build()
            androidx.core.app.NotificationManagerCompat.from(appContext).notify(READING_ID, n)
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    private fun endReadingProgress() {
        lastReadingToastMs = 0L
        try {
            androidx.core.app.NotificationManagerCompat.from(appContext).cancel(READING_ID)
        } catch (_: Exception) {
        }
    }
}
