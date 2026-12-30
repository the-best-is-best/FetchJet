package com.michelle.raouf.fetch_jet.feature.media_extractor

internal const val DENO_RELEASE_TAG = "v2.9.10"

internal enum class PinnedDenoArchive(val fileName: String, val sha256: String) {
    WINDOWS_X64("deno-x86_64-pc-windows-msvc.zip", "a450f28de01bcad49005eb4a1963883e871c19a0a1f642292882e5d079f3482d"),
    WINDOWS_ARM64("deno-aarch64-pc-windows-msvc.zip", "e596785f62cff5b634258f31b09bb13dc4ed5d545e8a6daad387d48821ca009f"),
    MAC_X64("deno-x86_64-apple-darwin.zip", "23cf3f22b41bed39eb3b417f75420125241a6813f82d2e13c582b3d7da54f26c"),
    MAC_ARM64("deno-aarch64-apple-darwin.zip", "ca251cc3a3e5372d6e3e45fe897f618b85b810996d23397d5c07c2581e7d0b85"),
    LINUX_X64("deno-x86_64-unknown-linux-gnu.zip", "8ce63c0f2940d01c56d01c24669876398f2308ace98791f0648e882e09cb2b63"),
    LINUX_ARM64("deno-aarch64-unknown-linux-gnu.zip", "1bd35139f9c0834e9b79d251584109cbe645954262f6378de313dae527d98e2c");

    val url: String get() = "https://github.com/denoland/deno/releases/download/$DENO_RELEASE_TAG/$fileName"
}

internal fun matchesPinnedDenoVersion(version: String?): Boolean =
    version == DENO_RELEASE_TAG.removePrefix("v")
