package com.michelle.raouf.fetch_jet.feature.media_extractor

internal class DesktopToolAssets(
    val ytDlpZip: String,
    val ytDlpProgram: String,
    val ffmpegUrl: String,
    val ffmpegSha256: String,
    val ffmpegGzipped: Boolean,
    val denoArchive: PinnedDenoArchive,
    val bundledQuickJs: String? = null,
    val legacyPlayer: Boolean = false,
    val ytDlpRepo: String = UPSTREAM_YT_DLP_REPO,
    val ffmpegMember: String? = null,
    val ffmpegBinarySha256: String? = null,
    val ffmpegMinMajor: Int = 6,
    val ffmpegMinMinor: Int = 0,
)

internal const val UPSTREAM_YT_DLP_REPO = "yt-dlp/yt-dlp"

internal expect val desktopToolAssets: DesktopToolAssets
