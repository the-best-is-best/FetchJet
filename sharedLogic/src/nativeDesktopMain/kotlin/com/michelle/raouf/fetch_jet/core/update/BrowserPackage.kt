package com.michelle.raouf.fetch_jet.core.update

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.DesktopPaths
import com.michelle.raouf.fetch_jet.core.filesystem.PrivateFolder
import com.michelle.raouf.fetch_jet.core.util.fileChecksumHex
import com.michelle.raouf.fetch_jet.platform.desktop.DesktopOs
import com.michelle.raouf.fetch_jet.platform.desktop.OsOpen
import com.michelle.raouf.fetch_jet.platform.desktop.join
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.URLProtocol
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.Path.Companion.toPath
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private data class BrowserInstaller(
    val name: String,
    val bytes: Long,
    val sha256: String,
    val signature: String,
)

private data class BrowserRelease(
    val tag: String,
    val host: String,
    val abi: Int,
    val publisherSpki: String,
    val bytes: Long,
    val sha256: String,
    val signature: String,
    val installer: BrowserInstaller? = null,
)

private val windowsX64: BrowserRelease? = null
private val macosArm64: BrowserRelease? = null
private val linuxX64: BrowserRelease? = null

@OptIn(ExperimentalEncodingApi::class, ExperimentalStdlibApi::class)
private fun BrowserRelease.signedDigest(digest: String, detached: String): Boolean {
    if (publisherSpki !in UPDATE_PUBLIC_KEYS || !digest.matches(Regex("[0-9a-f]{64}")) ||
        detached.length !in 88..104) return false
    return runCatching {
        DesktopOs.ecdsaP256Verify(Base64.decode(publisherSpki), digest.hexToByteArray(), Base64.decode(detached))
    }.getOrDefault(false)
}

private fun approvedBrowser() = when (DesktopOs.name) {
    "Windows" -> windowsX64
    "macOS" -> macosArm64
    "Linux" -> linuxX64
    else -> null
}?.takeIf {
    it.host == APP_VERSION && it.abi == 1 &&
        it.tag.matches(Regex("browser-[0-9]+[.][0-9]+[.][0-9]+-[1-9][0-9]*")) &&
        it.bytes in 1L..8388608L && it.signedDigest(it.sha256, it.signature)
}

fun browserPackageBytes(): String = approvedBrowser()?.bytes?.toString().orEmpty()

fun verifyBrowserPackage(path: String): Boolean {
    val release = approvedBrowser() ?: return false
    val expected = when (DesktopOs.name) {
        "Windows" -> path.endsWith("\\FetchJetTools\\Browser-v1\\FetchJetBrowser.exe")
        "macOS" -> path == "/Library/FetchJetTools/Browser-v1/FetchJetBrowser.app/Contents/MacOS/FetchJetBrowser"
        "Linux" -> path == "/opt/fetchjet/browser-v1/FetchJetBrowser"
        else -> false
    }
    if (!expected || DesktopOs.fileInfo(path)?.size != release.bytes) return false
    return runCatching {
        fileChecksumHex(path, "sha256") == release.sha256 && verifyUpdateSignature(path, release.signature)
    }.getOrDefault(false)
}


private fun approvedInstaller(release: BrowserRelease): BrowserInstaller? = release.installer?.takeIf {
    when (DesktopOs.name) {
        "Windows" -> it.name in setOf("FetchJetBrowserSetup.exe", "FetchJetBrowserSetup.msi")
        "macOS" -> it.name == "FetchJetBrowser-arm64.pkg"
        "Linux" -> it.name == "fetchjet-browser-amd64.deb"
        else -> false
    } &&
        it.bytes in 1L..33_554_432L && release.signedDigest(it.sha256, it.signature)
}

fun browserInstallerAvailable(): Boolean = approvedBrowser()?.let(::approvedInstaller) != null

fun verifyDownloadedBrowserInstaller(path: String): Boolean {
    val installer = approvedBrowser()?.let(::approvedInstaller) ?: return false
    val full = DesktopOs.fullPath(path)
    val folder = DesktopPaths.parentOf(full) ?: return false
    val parent = DesktopPaths.parentOf(folder) ?: return false
    if (!parent.equals(DesktopOs.fullPath(DesktopPaths.temp()).trimEnd('\\', '/'), ignoreCase = true) ||
        !DesktopPaths.nameOf(folder).matches(Regex("fetchjet-browser-[0-9a-f-]{36}")) ||
        DesktopPaths.nameOf(full) != installer.name) return false
    return runCatching {
        PrivateFolder.ensure(folder) && PrivateFolder.isOwnFile(full) &&
            DesktopOs.fileInfo(full)?.size == installer.bytes &&
            fileChecksumHex(full, "sha256") == installer.sha256 && verifyUpdateSignature(full, installer.signature)
    }.getOrDefault(false)
}

/**
 * Downloads an exact reviewed installer, never executes it or changes Program Files.
 * The release gate must have verified the final Authenticode signature before pinning.
 */
@OptIn(ExperimentalUuidApi::class)
suspend fun downloadBrowserInstaller(): String = withContext(Dispatchers.IO) {
    val release = checkNotNull(approvedBrowser())
    val installer = checkNotNull(approvedInstaller(release))
    val folder = DesktopOs.join(DesktopPaths.temp(), "fetchjet-browser-" + Uuid.random())
    check(DesktopOs.fileInfo(folder) == null && DesktopOs.createDirectories(folder) && PrivateFolder.ensure(folder))
    val partial = DesktopOs.join(folder, "payload.part")
    val target = DesktopOs.join(folder, installer.name)
    var complete = false
    var ownsPartial = false
    var ownsTarget = false
    try {
        val client = HttpClient(DesktopOs.httpEngine) {
            followRedirects = true
            expectSuccess = false
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000L
                socketTimeoutMillis = 30_000L
                requestTimeoutMillis = 120_000L
            }
        }
        try {
            val url = "https://github.com/the-best-is-best/fetchjet-tools/releases/download/${release.tag}/${installer.name}"
            val downloaded = withTimeoutOrNull(120_000L) {
                client.prepareGet(url) {
                    header(HttpHeaders.UserAgent, "FetchJet")
                    header(HttpHeaders.AcceptEncoding, "identity")
                }.execute { response ->
                    check(response.status.value == 200 && response.call.request.url.protocol == URLProtocol.HTTPS)
                    val declared = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    check(declared == null || declared == installer.bytes)
                    val output = checkNotNull(DesktopOs.openFile(partial, write = true, mode = OsOpen.MUST_CREATE))
                    ownsPartial = true
                    try {
                        val channel = response.bodyAsChannel()
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val count = channel.readAvailable(buffer, 0, buffer.size)
                            if (count < 0) break
                            if (count == 0) continue
                            check(total + count <= installer.bytes)
                            check(output.write(total, buffer, 0, count))
                            total += count
                        }
                        check(total == installer.bytes && output.flush())
                    } finally {
                        output.close()
                    }
                }
                true
            }
            check(downloaded == true) { "browser installer download timed out" }
        } finally {
            client.close()
        }
        check(PrivateFolder.isOwnFile(partial))
        check(DesktopOs.fileInfo(partial)?.size == installer.bytes)
        check(fileChecksumHex(partial, "sha256") == installer.sha256 && verifyUpdateSignature(partial, installer.signature))
        check(DesktopOs.move(partial, target, replace = false))
        ownsPartial = false
        ownsTarget = true
        check(PrivateFolder.isOwnFile(target) && DesktopOs.fileInfo(target)?.size == installer.bytes)
        check(fileChecksumHex(target, "sha256") == installer.sha256 && verifyUpdateSignature(target, installer.signature))
        complete = true
        target
    } finally {
        if (!complete) {
            if (ownsPartial) DesktopOs.deleteFile(partial)
            if (ownsTarget) DesktopOs.deleteFile(target)
            runCatching { AppFileSystem.delete(folder.toPath(), mustExist = false) }
        }
    }
}
