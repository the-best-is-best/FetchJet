package com.michelle.raouf.fetch_jet.core.update

import com.michelle.raouf.fetch_jet.core.util.fileChecksumHex
import com.michelle.raouf.fetch_jet.platform.desktop.DesktopOs

private data class BrowserRelease(
    val tag: String,
    val host: String,
    val abi: Int,
    val bytes: Long,
    val sha256: String,
    val signature: String,
)

private val windowsX64: BrowserRelease? = null

private fun approvedBrowser() = windowsX64?.takeIf {
    DesktopOs.name == "Windows" && it.host == APP_VERSION && it.abi == 1 &&
        it.tag.matches(Regex("browser-[0-9]+[.][0-9]+[.][0-9]+-[1-9][0-9]*")) &&
        it.bytes in 1L..8388608L && it.sha256.matches(Regex("[0-9a-f]{64}")) &&
        it.signature.length in 88..104
}

fun browserPackageBytes(): String = approvedBrowser()?.bytes?.toString().orEmpty()

fun verifyBrowserPackage(path: String): Boolean {
    val release = approvedBrowser() ?: return false
    if (!path.endsWith("\\FetchJetTools\\Browser-v1\\FetchJetBrowser.exe")) return false
    return runCatching {
        fileChecksumHex(path, "sha256") == release.sha256 && verifyUpdateSignature(path, release.signature)
    }.getOrDefault(false)
}
