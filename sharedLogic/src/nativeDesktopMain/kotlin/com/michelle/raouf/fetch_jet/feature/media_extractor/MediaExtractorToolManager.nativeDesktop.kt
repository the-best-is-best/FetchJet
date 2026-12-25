package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.log.AppLog
import com.michelle.raouf.fetch_jet.core.util.hashFileHex
import com.michelle.raouf.fetch_jet.feature.archive_extract.GzipSource
import okio.Path.Companion.toPath
import okio.buffer
import okio.use
import com.michelle.raouf.fetch_jet.core.network.AppHttp
import com.michelle.raouf.fetch_jet.platform.desktop.DesktopApp
import com.michelle.raouf.fetch_jet.platform.desktop.DesktopOs
import com.michelle.raouf.fetch_jet.platform.desktop.DesktopZip
import com.michelle.raouf.fetch_jet.platform.desktop.exists
import com.michelle.raouf.fetch_jet.platform.desktop.join
import com.michelle.raouf.fetch_jet.platform.desktop.runProcess
import com.tbib.kmp_localization.LocalizationManager
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.HashingSink
import okio.blackholeSink

actual fun getMediaExtractorToolStatus(): String {
    val ytdlp = getExistingYtDlpBinary()
    val ffmpeg = getExistingFfmpegBinary()
    return when {
        ytdlp != null && (ffmpeg != null || isSystemFfmpegInstalled()) -> LocalizationManager.Strings.sysToolsReadyYtDlpFfmpeg
        ytdlp != null -> LocalizationManager.Strings.sysToolsReadyYtDlpNoFfmpeg
        else -> LocalizationManager.Strings.sysToolsNotInstalled
    }
}

actual fun getJsRuntimeStatus(): JsRuntimeStatus =
    if (desktopToolAssets.bundledQuickJs != null) JsRuntimeStatus(name = "QuickJS", isReady = getExistingQuickJsBinary() != null)
    else JsRuntimeStatus(name = "deno", isReady = getExistingDenoBinary() != null)

actual fun isMediaExtractorToolInstalled(): Boolean = getExistingYtDlpBinary() != null

actual fun isFfmpegToolInstalled(): Boolean = getExistingFfmpegBinary() != null || isSystemFfmpegInstalled()

actual fun getMediaToolsDirectory(): String = getToolsDir()

private const val CONNECT_TIMEOUT_MS = 15_000L
private const val READ_TIMEOUT_MS = 60_000L
private const val MAX_TOOL_BYTES = 400L * 1024 * 1024
private val YT_DLP_ASSET: String get() = desktopToolAssets.ytDlpZip
private val DENO_ASSET: String get() = desktopToolAssets.denoZip

private suspend fun readText(url: String): String =
    AppHttp.client.prepareGet(url) {
        timeout {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            socketTimeoutMillis = READ_TIMEOUT_MS
        }
        header(HttpHeaders.UserAgent, "FetchJet")
    }.execute { response ->
        check(response.status.value in 200..299) { "HTTP ${response.status.value} for $url" }
        val limit = 1024 * 1024L
        check((response.contentLength() ?: 0L) <= limit) { "Media tool metadata too large" }
        val channel = response.bodyAsChannel()
        val bytes = ByteArray(8192)
        val out = Buffer()
        while (true) {
            val count = channel.readAvailable(bytes, 0, bytes.size)
            if (count < 0) break
            if (count == 0) continue
            check(out.size + count <= limit) { "Media tool metadata too large" }
            out.write(bytes, 0, count)
        }
        out.readUtf8()
    }

internal suspend fun downloadTo(url: String, dest: String, onProgress: (Float?) -> Unit = {}): String {
    val tmp = "$dest.tmp"
    val out = DesktopOs.openFile(tmp, write = true) ?: throw IllegalStateException("cannot write $tmp")
    val digest = HashingSink.sha256(blackholeSink())
    val pending = Buffer()
    var offset = 0L
    var closed = false
    try {
        AppHttp.client.prepareGet(url) {
            timeout {
                connectTimeoutMillis = CONNECT_TIMEOUT_MS
                socketTimeoutMillis = READ_TIMEOUT_MS
            }
            header(HttpHeaders.UserAgent, "FetchJet")
        }.execute { response ->
            if (response.status.value !in 200..299) {
                throw IllegalStateException("HTTP ${response.status.value} for $url")
            }
            val length = response.contentLength() ?: -1L
            val channel = response.bodyAsChannel()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            var lastReported = -1
            while (true) {
                val read = channel.readAvailable(buffer, 0, buffer.size)
                if (read < 0) break
                if (read == 0) continue
                if (total + read > MAX_TOOL_BYTES) {
                    throw IllegalStateException("Download exceeds ${MAX_TOOL_BYTES / 1024 / 1024} MB")
                }
                if (!out.write(offset, buffer, 0, read)) throw IllegalStateException("cannot write $tmp")
                offset += read
                pending.write(buffer, 0, read)
                digest.write(pending, read.toLong())
                total += read
                if (length > 0) {
                    val percent = (total * 100 / length).toInt()
                    if (percent != lastReported) {
                        lastReported = percent
                        onProgress(percent / 100f)
                    }
                } else {
                    onProgress(null)
                }
            }
            if (length > 0 && total != length) throw IllegalStateException("download interrupted")
        }
        out.close()
        closed = true
        if (!DesktopOs.move(tmp, dest, replace = true)) throw IllegalStateException("cannot save $dest")
        return digest.hash.hex()
    } finally {
        if (!closed) {
            out.close()
            DesktopOs.deleteFile(tmp)
        }
    }
}

private val YT_DLP_REPO: String get() = desktopToolAssets.ytDlpRepo
private val ytDlpPinsTag: Boolean get() = YT_DLP_REPO != UPSTREAM_YT_DLP_REPO

private fun ytDlpReleaseBase(tag: String): String = "https://github.com/$YT_DLP_REPO/releases/download/$tag"

private fun ytDlpTagFile(toolsDir: String): String = DesktopOs.join(toolsDir, "yt-dlp.release")

private fun installedYtDlpTag(toolsDir: String): String =
    runCatching { AppFileSystem.read(ytDlpTagFile(toolsDir).toPath()) { readUtf8() }.trim() }.getOrDefault("")

private suspend fun fetchPublishedYtDlpSha256(assetName: String, tag: String): String? = try {
    publishedToolDigest(readText("${ytDlpReleaseBase(tag)}/SHA2-256SUMS"), assetName)
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

private fun unzipOne(zipFile: String, fileName: String, toolsDir: String): Boolean {
    val tmp = DesktopOs.join(toolsDir, "$fileName.tmp")
    val found = DesktopZip.unzipEntryTo(zipFile, tmp) { it.name.substringAfterLast('/') == fileName }
    if (!found) return false
    DesktopOs.makeExecutable(tmp)
    if (!DesktopOs.move(tmp, DesktopOs.join(toolsDir, fileName), replace = true)) {
        DesktopOs.deleteFile(tmp)
        throw IllegalStateException("cannot replace $fileName (is it running?)")
    }
    return true
}

private suspend fun installedVersion(binary: String, timeoutSec: Long = 30): String? = try {
    val result = DesktopOs.runProcess(
        listOf(binary, "--version"), environment = ytDlpEnvironment, mergeStderr = true, timeoutMs = timeoutSec * 1000
    )
    if (result.timedOut || result.exitCode != 0) null else Regex("\\d+(\\.\\d+)+").find(result.stdout)?.value
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

private fun sameVersion(installed: String?, latestTag: String?): Boolean =
    latestTag == null || installed == null || installed == latestTag.removePrefix("v")

private suspend fun installYtDlp(toolsDir: String, onProgress: (ToolDownloadProgress) -> Unit, latestTag: String? = null) {
    val tag = exactMediaReleaseTag(latestTag ?: latestGitHubReleaseTag(YT_DLP_REPO))
        ?: throw IllegalStateException("yt-dlp immutable release tag unavailable")
    val expected = fetchPublishedYtDlpSha256(YT_DLP_ASSET, tag)
        ?: throw IllegalStateException("yt-dlp checksum list not available, try again later")
    val zip = DesktopOs.join(toolsDir, "$YT_DLP_ASSET.download")
    val live = ytDlpFolder()
    val fresh = DesktopOs.join(toolsDir, "yt-dlp-dir.new")
    val old = DesktopOs.join(toolsDir, "yt-dlp-dir.old")
    val swap = MediaToolDirectorySwap({ DesktopOs.exists(it) }, { from, to -> DesktopOs.move(from, to, replace = false) }, { DesktopOs.deleteRecursively(it) })
    check(swap.recover(live, old)) { "could not restore the previous yt-dlp" }
    try {
        val actual = downloadTo("${ytDlpReleaseBase(tag)}/$YT_DLP_ASSET", zip) {
            onProgress(ToolDownloadProgress("yt-dlp", it))
        }
        if (expected != actual) {
            throw IllegalStateException("yt-dlp checksum mismatch (expected $expected, got $actual)")
        }
        DesktopOs.deleteRecursively(fresh)
        DesktopZip.unzip(zip, fresh)
        val binary = DesktopOs.join(fresh, ytDlpProgramName())
        check(DesktopOs.fileInfo(binary)?.isDirectory == false) { "yt-dlp program missing in $YT_DLP_ASSET" }
        DesktopOs.makeExecutable(binary)
        val version = installedVersion(binary, timeoutSec = 180)
        check(version != null && (ytDlpPinsTag || version == tag.removePrefix("v"))) { "the new yt-dlp did not report the selected version" }
        val usableLive = !DesktopOs.exists(old) || installedVersion(DesktopOs.join(live, ytDlpProgramName())) != null
        check(swap.activate(live, fresh, old) { usableLive }) { "could not activate yt-dlp; previous copy retained" }
        DesktopOs.deleteFile(DesktopOs.join(toolsDir, programName("yt-dlp")))
        AppFileSystem.write(ytDlpTagFile(toolsDir).toPath()) { writeUtf8(tag) }
    } finally {
        DesktopOs.deleteFile(zip)
        DesktopOs.deleteRecursively(fresh)
    }
}

private suspend fun installFfmpeg(toolsDir: String, onProgress: (ToolDownloadProgress) -> Unit) {
    val assets = desktopToolAssets
    val download = DesktopOs.join(toolsDir, "ffmpeg.download")
    try {
        val actual = downloadTo(assets.ffmpegUrl, download) { onProgress(ToolDownloadProgress("FFmpeg", it)) }
        check(actual == assets.ffmpegSha256) { "ffmpeg checksum mismatch (expected ${assets.ffmpegSha256}, got $actual)" }
        installPinnedFfmpegArchive(toolsDir, download)
    } finally {
        DesktopOs.deleteFile(download)
    }
}

internal suspend fun installPinnedFfmpegArchive(toolsDir: String, archive: String) {
    val assets = desktopToolAssets
    check(hashFileHex(archive.toPath(), "sha256") == assets.ffmpegSha256) { "ffmpeg archive checksum mismatch" }
    val stage = DesktopOs.join(toolsDir, "ffmpeg-stage-" + kotlin.random.Random.nextLong().toString())
    check(!DesktopOs.exists(stage) && DesktopOs.createDirectories(stage)) { "cannot create private ffmpeg staging directory" }
    val target = DesktopOs.join(toolsDir, programName("ffmpeg"))
    try {
        val member = assets.ffmpegMember
        val candidate = when {
            member != null && assets.ffmpegUrl.endsWith(".zip") -> {
                val output = DesktopOs.join(stage, programName("ffmpeg"))
                check(DesktopZip.unzipEntryTo(archive, output) { it.name == member }) { "ffmpeg archive member missing" }
                output
            }
            member != null && assets.ffmpegUrl.endsWith(".tar.xz") -> {
                check(member.split('/').all { it.isNotEmpty() && it != "." && it != ".." }) { "invalid pinned archive member" }
                val result = DesktopOs.runProcess(listOf("/usr/bin/tar", "-xf", archive, "-C", stage,
                    "--no-same-owner", "--no-same-permissions", "--", member), mergeStderr = true,
                    timeoutMs = 180_000, maxOutputBytes = 32 * 1024)
                check(!result.timedOut && result.exitCode == 0) { "could not extract the pinned FFmpeg archive" }
                DesktopOs.join(stage, member)
            }
            assets.ffmpegGzipped -> {
                val output = DesktopOs.join(stage, programName("ffmpeg"))
                GzipSource(AppFileSystem.source(archive.toPath()).buffer()).buffer().use { input ->
                    AppFileSystem.sink(output.toPath()).buffer().use { out -> out.writeAll(input) }
                }
                output
            }
            else -> error("unsupported pinned FFmpeg archive")
        }
        val digest = assets.ffmpegBinarySha256
        check(member == null || digest != null) { "missing pinned FFmpeg binary checksum" }
        if (digest != null) {
            check(hashFileHex(candidate.toPath(), "sha256") == digest) { "ffmpeg executable checksum mismatch" }
        }
        DesktopOs.makeExecutable(candidate)
        check(supportedFfmpegBinary(candidate)) { "the new ffmpeg does not report the required version" }
        AppFileSystem.atomicMove(candidate.toPath(), target.toPath())
    } finally {
        DesktopOs.deleteRecursively(stage)
    }
}

private suspend fun ffmpegNeedsInstall(): Boolean {
    val bin = getInstalledFfmpegBinary() ?: return !isSystemFfmpegInstalled()
    return !supportedFfmpegBinary(bin)
}

private suspend fun installDeno(toolsDir: String, onProgress: (ToolDownloadProgress) -> Unit) {
    val base = "https://github.com/denoland/deno/releases/latest/download/$DENO_ASSET"
    val expected = try {
        Regex("\\b[0-9a-fA-F]{64}\\b").find(readText("$base.sha256sum"))?.value?.lowercase()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    } ?: throw IllegalStateException("deno checksum not available, try again later")
    val zip = DesktopOs.join(toolsDir, "deno.zip")
    try {
        val actual = downloadTo(base, zip) { onProgress(ToolDownloadProgress("deno", it)) }
        if (expected != actual) {
            throw IllegalStateException("deno checksum mismatch (expected $expected, got $actual)")
        }
        if (!unzipOne(zip, programName("deno"), toolsDir)) throw IllegalStateException("$DENO_ASSET did not contain ${programName("deno")}")
    } finally {
        DesktopOs.deleteFile(zip)
    }
}

private suspend fun installJsRuntime(toolsDir: String, onProgress: (ToolDownloadProgress) -> Unit) {
    if (desktopToolAssets.bundledQuickJs == null) installDeno(toolsDir, onProgress)
}

actual suspend fun downloadMediaExtractorTool(onProgress: (ToolDownloadProgress) -> Unit): Boolean =
    withContext(Dispatchers.IO) {
        try {
            val toolsDir = getToolsDir()
            installYtDlp(toolsDir, onProgress)
            installFfmpeg(toolsDir, onProgress)
            try {
                installJsRuntime(toolsDir, onProgress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("JS runtime could not be installed: ${e.message}")
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.e("media tools could not be installed: ${e.stackTraceToString()}")
            false
        }
    }

actual suspend fun autoUpdateMediaTools(onProgress: (ToolDownloadProgress) -> Unit): Boolean =
    withContext(Dispatchers.IO) {
        if (!DesktopApp.automaticDownloads) return@withContext false
        val toolsDir = getToolsDir()
        var changed = false
        suspend fun step(name: String, needed: suspend () -> Boolean, install: suspend () -> Unit) {
            try {
                if (needed()) {
                    install()
                    changed = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("$name auto-update failed: ${e.message}")
            }
        }

        val bundledQuickJs = desktopToolAssets.bundledQuickJs != null
        val ytDlpTag = latestGitHubReleaseTag(YT_DLP_REPO)
        val denoTag = if (!bundledQuickJs) latestGitHubReleaseTag("denoland/deno") else null
        step("yt-dlp", {
            val bin = getExistingYtDlpBinary()
            when {
                bin == null || ytDlpFolderBinary() == null -> true
                ytDlpPinsTag -> ytDlpTag != null && installedYtDlpTag(toolsDir) != ytDlpTag
                else -> !sameVersion(installedVersion(bin), ytDlpTag)
            }
        }) { installYtDlp(toolsDir, onProgress, ytDlpTag) }
        step("ffmpeg", { ffmpegNeedsInstall() }) {
            installFfmpeg(toolsDir, onProgress)
        }
        if (!bundledQuickJs) step("deno", {
            val bin = getExistingDenoBinary()
            bin == null || !sameVersion(installedVersion(bin), denoTag)
        }) { installDeno(toolsDir, onProgress) }
        changed
    }

internal actual val toolUpdateSwapsAtomically: Boolean = true
