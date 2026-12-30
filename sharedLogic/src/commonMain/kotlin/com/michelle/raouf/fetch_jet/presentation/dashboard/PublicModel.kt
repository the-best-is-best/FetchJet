package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.core.network.NetworkClient
import com.michelle.raouf.fetch_jet.core.network.NetworkSettings
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

private val idPattern = Regex("[a-zA-Z0-9_][a-zA-Z0-9_-]{0,95}/[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,95}")
private val reserved = setOf("api", "datasets", "spaces", "models", "docs", "blog", "organizations", "users", "settings", "collections", "papers", "posts", "learn", "join", "login", "oauth", "assets", "static", "cdn", "tasks", "search", "discussions", "inference", "pricing", "enterprise", "security", "chat", "resolve", "tree", "blob")
private val digest = Regex("[a-fA-F0-9]{64}")
private const val limit = 1_048_576

private val pinnedTree = Regex("""https://huggingface[.]co/([^/]+/[^/]+)/tree/([0-9a-f]{40})/?""")
internal fun pinnedRevision(input: String) = pinnedTree.matchEntire(input.trim())?.groupValues?.get(2)

fun publicModelId(input: String): String? {
    val text = input.trim()
    if (text.length !in 3..224) return null
    val host = "https://huggingface.co/"
    val full = text.startsWith(host, ignoreCase = true)
    val id = pinnedTree.matchEntire(text)?.groupValues?.get(1) ?: if (full) text.drop(host.length).removeSuffix("/") else text
    if (!idPattern.matches(id) || ".." in id || "--" in id || id.endsWith('.') || id.endsWith('-') ||
        id.substringBefore('/').endsWith('-') || id.substringBefore('/').lowercase() in reserved ||
        id.endsWith(".git", true)) return null
    if (!full && '.' in id && !id.substringAfterLast('.').first().isDigit()) return null
    return id
}

enum class ModelFileHashKind { SHA256, GIT_BLOB, MISSING }

data class ModelFile(val name: String, val bytes: Long?, val sha256: String?, val gitBlob: String? = null) {
    val hashKind: ModelFileHashKind
        get() = when {
            !sha256.isNullOrBlank() -> ModelFileHashKind.SHA256
            !gitBlob.isNullOrBlank() -> ModelFileHashKind.GIT_BLOB
            else -> ModelFileHashKind.MISSING
        }
}
internal data class ModelInfo(val message: ModelLabels.() -> String, val files: List<ModelFile> = emptyList(), val picker: ModelPicker? = null)

private val invalid = ModelInfo({ this.invalid })
private val large = ModelInfo({ this.large })
private val restricted = ModelInfo({ this.restricted })
private val retry = ModelInfo({ this.retry })

internal fun readModel(id: String, status: Int, body: ByteArray): ModelInfo {
    when (status) {
        200 -> Unit
        401, 403 -> return restricted
        404 -> return ModelInfo({ this.invalid })
        429 -> return ModelInfo({ this.busy })
        in 300..399 -> return ModelInfo({ this.direct })
        else -> return retry
    }
    if (body.size > limit) return large
    return try {
        val model = Json.parseToJsonElement(body.decodeToString(throwOnInvalidSequence = true)).jsonObject
        if (model["private"] != JsonPrimitive(false) || model["gated"] != JsonPrimitive(false)) return restricted
        if (model["id"] != JsonPrimitive(id)) return invalid
        val entries = model["siblings"]?.jsonArray ?: return invalid
        if (entries.size > 2048) return large
        if (entries.isEmpty()) return ModelInfo({ this.empty })
        val names = mutableSetOf<String>()
        val files = entries.map { entry ->
            val item = entry.jsonObject
            val name = item["rfilename"]?.jsonPrimitive?.takeIf { it.isString }?.content ?: return invalid
            if (name.length !in 1..512 || name.any { it.isISOControl() || it in "\\:" || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' } ||
                name.split('/').any { it.isBlank() || it == "." || it == ".." } || !names.add(name)) return invalid
            val lfs = item["lfs"]?.takeUnless { it == JsonNull }?.jsonObject
            val size = (item["size"] ?: lfs?.get("size"))?.takeUnless { it == JsonNull }?.let {
                if (it.jsonPrimitive.isString) return invalid
                it.jsonPrimitive.longOrNull?.takeIf { n -> n >= 0 } ?: return invalid
            }
            val hash = lfs?.get("sha256")?.takeUnless { it == JsonNull }?.let {
                it.jsonPrimitive.takeIf { p -> p.isString && digest.matches(p.content) }?.content?.lowercase() ?: return invalid
            }
            val blob = if (lfs == null) item["blobId"]?.jsonPrimitive?.content
                ?.takeIf { it.matches(Regex("[0-9a-f]{40}")) } else null
            ModelFile(name, size, hash, blob)
        }
        val revision = model["sha"]?.jsonPrimitive?.takeIf { it.isString }?.content ?: return invalid
        val picker = ModelPicker.create(id, revision, files)
            ?: return ModelInfo({ this.broken })
        ModelInfo({ "$id · ${this.files} ${files.size}" }, files, picker)
    } catch (_: Exception) { invalid }
}

internal expect fun modelClient(): HttpClient

internal val publicModelHttp = NetworkClient { modelClient() }

internal fun HttpClientConfig<*>.anonymousModelDefaults() {
    followRedirects = false
    expectSuccess = false
    engine { proxy = NetworkSettings.ktorProxy() }
    install(HttpTimeout) {
        requestTimeoutMillis = null
        connectTimeoutMillis = 8000
        socketTimeoutMillis = 60000
    }
}

internal suspend fun inspectModel(id: String, pin: String? = null): ModelInfo = withContext(Dispatchers.Default) {
    if (publicModelId("https://huggingface.co/$id") != id ||
        (pin != null && !Regex("[0-9a-f]{40}").matches(pin))) return@withContext invalid
    val path = if (pin == null) id else "$id/revision/$pin"
    try {
        withTimeoutOrNull(16000) {
            publicModelHttp.current.prepareGet("https://huggingface.co/api/models/$path?blobs=true") {
                header("Accept", "application/json")
                header("Accept-Encoding", "identity")
            }.execute { response ->
                if (response.status.value != 200) return@execute readModel(id, response.status.value, byteArrayOf())
                if ((response.headers["Content-Length"]?.toLongOrNull() ?: 0) > limit) return@execute large
                val channel = response.bodyAsChannel()
                val data = ByteArray(limit + 1)
                var offset = 0
                while (offset <= limit) {
                    val count = channel.readAvailable(data, offset, data.size - offset)
                    if (count < 0) break
                    offset += count
                }
                if (offset > limit) large else readModel(id, 200, data.copyOf(offset)).let {
                    if (pin != null && it.picker != null && it.picker.revision != pin) invalid else it
                }
            }
        } ?: retry
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { retry }
}
