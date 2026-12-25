/*
 * This file is derived from YTDLnis (https://github.com/deniscerri/ytdlnis),
 * Copyright (C) Denis Çerri and contributors, licensed under the GNU General Public License v3.0.
 * Modified for FetchJet (Copyright (C) 2026 Michelle Raouf). FetchJet as a whole is distributed
 * under the GNU General Public License v3.0 or later; see the LICENSE file in the repository root.
 */
package com.deniscerri.ytdl.core

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.core.models.ExecuteException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import com.michelle.raouf.fetch_jet.feature.media_extractor.MediaToolDirectorySwap
import com.michelle.raouf.fetch_jet.feature.media_extractor.exactMediaReleaseTag
import com.michelle.raouf.fetch_jet.feature.media_extractor.publishedToolDigest

internal object YTDLUpdater {
    private const val TAG = "YTDLUpdater"

    private const val dlpBinaryName = "yt-dlp"
    private const val dlpVersionKey = "dlpVersion"
    private const val dlpVersionNameKey = "dlpVersionName"

    @Throws(IOException::class, ExecuteException::class)
    internal fun update(
        appContext: Context?,
        updateChannel: RuntimeManager.UpdateChannel = RuntimeManager.UpdateChannel.STABLE
    ): RuntimeManager.UpdateStatus {
        if (appContext == null) return RuntimeManager.UpdateStatus.ALREADY_UP_TO_DATE

        val jsonString = fetchJsonFromUrl(updateChannel.apiUrl)
            ?: throw IOException("Failed to fetch update info")
        val json = JSONObject(jsonString)
        val newVersion = exactMediaReleaseTag(json.optString("tag_name"))
            ?: throw IOException("Invalid yt-dlp release tag")
        val ytdlpDir = getYTDLDir(appContext)
        if (!ytdlpDir.exists() && !ytdlpDir.mkdirs()) throw IOException("Unable to create media tools directory")
        val binary = File(ytdlpDir, dlpBinaryName)
        val backup = File(ytdlpDir, "$dlpBinaryName.previous")
        val swap = mediaSwap()
        check(swap.recover(binary.path, backup.path)) { "Unable to restore previous yt-dlp" }
        if (readVersion(binary) == newVersion.removePrefix("v")) return RuntimeManager.UpdateStatus.ALREADY_UP_TO_DATE

        val release = "https://github.com/yt-dlp/yt-dlp/releases/download/$newVersion"
        val expected = fetchJsonFromUrl("$release/SHA2-256SUMS")?.let { publishedToolDigest(it, dlpBinaryName) }
            ?: throw IOException("yt-dlp published checksum unavailable")
        val downloadUrl = "$release/$dlpBinaryName"
        validateAsset(json, downloadUrl, expected)
        val file = File.createTempFile("yt-dlp-", ".download", ytdlpDir)
        try {
            download(file, downloadUrl, expected)
            check(readVersion(file) == newVersion.removePrefix("v")) { "yt-dlp candidate version mismatch" }
            file.setExecutable(true, false)
            check(swap.activate(binary.path, file.path, backup.path) { readVersion(binary) != null }) {
                "Unable to activate yt-dlp; previous copy retained"
            }
        } finally {
            file.delete()
        }
        updateSharedPrefs(appContext, newVersion, json.optString("name"))
        return RuntimeManager.UpdateStatus.DONE
    }

    internal fun recoverPrevious(ytdlpDir: File): Boolean = mediaSwap().recover(
        File(ytdlpDir, dlpBinaryName).path, File(ytdlpDir, "$dlpBinaryName.previous").path
    )

    private fun mediaSwap() = MediaToolDirectorySwap(
        { File(it).exists() },
        { from, to -> !File(to).exists() && File(from).renameTo(File(to)) },
        { File(it).delete() }
    )

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n == 0) continue
            if (out.size() + n > limit) throw IOException("Media tool metadata too large")
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun readVersion(file: File): String? = runCatching {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("yt_dlp/version.py") ?: return null
            val contents = zip.getInputStream(entry).use { readBounded(it, 128 * 1024).toString(Charsets.UTF_8) }
            Regex("(?m)^__version__\\s*=\\s*['\\\"]([^'\\\"]+)['\\\"]").find(contents)?.groupValues?.get(1)
        }
    }.getOrNull()

    private fun fetchJsonFromUrl(apiUrl: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(apiUrl)
            connection = com.michelle.raouf.fetch_jet.core.network.openAppConnection(url)
            connection.requestMethod = "GET"
            connection.connectTimeout = 10000
            connection.readTimeout = 10000

            if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                connection.inputStream.use { readBounded(it, 1024 * 1024).toString(Charsets.UTF_8) }
            } else {
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching update JSON", e)
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun validateAsset(json: JSONObject, expectedUrl: String, expected: String) {
        val assets = json.getJSONArray("assets")
        val matches = (0 until assets.length()).map { assets.getJSONObject(it) }
            .filter { it.optString("name") == dlpBinaryName }
        val asset = matches.singleOrNull() ?: throw IOException("yt-dlp release asset missing or ambiguous")
        check(asset.optString("browser_download_url") == expectedUrl) { "Unexpected yt-dlp release asset URL" }
        val digest = asset.optString("digest")
        if (digest.isNotBlank() && digest != "null") {
            check(digest.equals("sha256:$expected", ignoreCase = true)) { "yt-dlp release digest mismatch" }
        }
    }

    private fun download(file: File, url: String, expected: String) {
        val connection = com.michelle.raouf.fetch_jet.core.network.openAppConnection(URL(url))
        try {
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("yt-dlp download failed")
            val advertised = connection.getHeaderField("Content-Length")?.toLongOrNull()
            val max = 64L * 1024 * 1024
            if (advertised != null && advertised !in 1..max) throw IOException("Invalid yt-dlp download size")
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            connection.inputStream.use { input ->
                file.outputStream().use { output ->
                    val b = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(b)
                        if (n < 0) break
                        if (n == 0) continue
                        total += n
                        if (total > max) throw IOException("yt-dlp download too large")
                        digest.update(b, 0, n)
                        output.write(b, 0, n)
                    }
                    output.fd.sync()
                }
            }
            check(total > 0 && (advertised == null || total == advertised)) { "yt-dlp download incomplete" }
            check(digest.digest().joinToString("") { "%02x".format(it) } == expected) { "yt-dlp SHA-256 mismatch" }
        } finally {
            connection.disconnect()
        }
    }

    private fun updateSharedPrefs(appContext: Context, tag: String, name: String) {
        PreferenceManager.getDefaultSharedPreferences(appContext).edit {
            putString(dlpVersionKey, tag)
            putString(dlpVersionNameKey, name)
        }
    }

    private fun getYTDLDir(appContext: Context): File {
        val baseDir = File(appContext.noBackupFilesDir, RuntimeManager.BASENAME)
        return File(baseDir, RuntimeManager.ytdlpDirName)
    }

    fun version(appContext: Context?): String? =
        appContext?.let { readVersion(File(getYTDLDir(it), dlpBinaryName)) ?: PreferenceManager.getDefaultSharedPreferences(it).getString(dlpVersionKey, "") }

    fun versionName(appContext: Context?): String? =
        appContext?.let { context ->
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            val actual = readVersion(File(getYTDLDir(context), dlpBinaryName))
            if (actual != null && actual != prefs.getString(dlpVersionKey, "")?.removePrefix("v")) actual
            else prefs.getString(dlpVersionNameKey, "")?.takeIf { it.isNotBlank() } ?: actual
        }
}