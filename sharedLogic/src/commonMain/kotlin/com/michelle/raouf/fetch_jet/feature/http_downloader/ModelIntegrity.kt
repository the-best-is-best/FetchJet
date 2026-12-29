package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.presentation.dashboard.publicModelId
import com.michelle.raouf.fetch_jet.presentation.dashboard.publicModelHttp
import io.ktor.http.Url
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.HashingSink
import okio.Path
import okio.Path.Companion.toPath
import okio.blackholeSink
import okio.buffer
import okio.use

internal val DownloadTask.isModelTransfer: Boolean
    get() = modelBytes >= 0 || modelRoot.isNotEmpty() || modelRelative.isNotEmpty() ||
        modelBlob.isNotEmpty() || playlistId.startsWith("hf-task_")

private val pinnedFile = Regex("""https://huggingface[.]co/([^/]+/[^/]+)/resolve/[0-9a-f]{40}/(.+)""")
private val pinnedHash = Regex("sha256:[0-9a-f]{64}")
private val blobId = Regex("[0-9a-f]{40}")

internal fun DownloadTask.checkModelRequest() {
    val match = checkNotNull(pinnedFile.matchEntire(url)) { "Invalid model link" }
    val repo = match.groupValues[1]
    check(publicModelId("https://huggingface.co/$repo") == repo &&
        match.groupValues[2] == modelRelative.split('/').joinToString("/") { it.encodeURLPathPart() })
    check(modelBytes >= 0 && modelRoot.isNotBlank() && requestHeaders.isEmpty() &&
        sourceUrl == null && sourceCookie == null)
    check(if (expectedChecksum == null) blobId.matches(modelBlob)
        else pinnedHash.matches(expectedChecksum) && modelBlob.isEmpty())
}

internal fun modelTransferClient(url: String): io.ktor.client.HttpClient {
    val target = Url(url)
    check(target.protocol.name == "https" && target.port == 443 && target.user == null && target.password == null &&
        (target.host == "huggingface.co" || target.host.endsWith(".huggingface.co") || target.host.endsWith(".hf.co"))) {
        "Unexpected model redirect"
    }
    return publicModelHttp.current
}

internal fun HttpChunkDownloader.transferClient(taskId: String, url: String) =
    if (checkNotNull(tasksState.value[taskId]).isModelTransfer) modelTransferClient(url) else client

internal fun DownloadTask.checkModelPath(target: Path = destinationPath.toPath() / fileName) {
    val root = modelRoot.toPath()
    val segments = modelRelative.split('/')
    check(root.isAbsolute && AppFileSystem.canonicalize(root) == root &&
        AppFileSystem.metadata(root).symlinkTarget == null && AppFileSystem.metadata(root).isDirectory)
    check(segments.all { it.isNotBlank() && it != "." && it != ".." && '\\' !in it && ':' !in it })
    var path = root
    for (segment in segments) {
        path /= segment
        check(AppFileSystem.metadataOrNull(path)?.symlinkTarget == null) { "Unsafe model destination" }
    }
    check(path == target && path.parent == destinationPath.toPath() && fileName == path.name)
}

internal suspend fun DownloadTask.checkModelFile(file: Path, size: Long) {
    if (modelBytes < 0) return
    if (size != modelBytes || AppFileSystem.metadata(file).size != modelBytes)
        throw ChecksumMismatchException("expected $modelBytes bytes")
    // A non-LFS blobId identifies a Git blob, not a bare SHA-1 or a provider SHA-256.
    if (modelBlob.isEmpty()) return
    val context = currentCoroutineContext()
    val hash = HashingSink.sha1(blackholeSink())
    hash.buffer().use { sink ->
        sink.writeUtf8("blob $size\u0000")
        AppFileSystem.source(file).use { source ->
            while (true) {
                context.ensureActive()
                if (source.read(sink.buffer, 65536L) < 0) break
                sink.emitCompleteSegments()
            }
        }
    }
    if (hash.hash.hex() != modelBlob) throw ChecksumMismatchException("Git blob ID")
}
