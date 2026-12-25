package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.platform.win.WinApp

private const val LEGACY_YT_DLP_REPO = "nicolaasjan/yt-dlp"
private const val LEGACY_YT_DLP_ZIP = "yt-dlp_win7.zip"

private val windowsToolAssets: DesktopToolAssets by lazy {
    DesktopToolAssets(
        ytDlpZip = if (WinApp.isLegacy) LEGACY_YT_DLP_ZIP else "yt-dlp_win.zip",
        ytDlpProgram = "yt-dlp.exe",
        ffmpegUrl = if (WinApp.isLegacy) "https://github.com/eugeneware/ffmpeg-static/releases/download/b6.1.1/ffmpeg-win32-x64.gz"
            else "https://github.com/FFmpeg-Builds/FFmpeg-Builds/releases/download/autobuild-2026-12-24-14-01/ffmpeg-n9.1-58-gdc3fa0e87b-win64-gpl-9.1.zip",
        ffmpegSha256 = if (WinApp.isLegacy) "8883a3dffbd0a16cf4ef95206ea05283f78908dbfb118f73c83f4951dcc06d77"
            else "2fc2b6114495baaf4f86d880f180122998ba0cb6befbc96fd85c88bf400bd76d",
        ffmpegGzipped = WinApp.isLegacy,
        ffmpegMember = if (WinApp.isLegacy) null else "ffmpeg-n9.1-58-gdc3fa0e87b-win64-gpl-9.1/bin/ffmpeg.exe",
        ffmpegBinarySha256 = if (WinApp.isLegacy) null else "ed63b393b7d55bb74469759ab64a1a51daf94b3ca064c71d6ebef228f4641b8e",
        ffmpegMinMajor = if (WinApp.isLegacy) 6 else 9,
        ffmpegMinMinor = if (WinApp.isLegacy) 0 else 1,
        denoZip = "deno-x86_64-pc-windows-msvc.zip",
        bundledQuickJs = if (WinApp.isLegacy && WinApp.exeDir.isNotEmpty()) "${WinApp.exeDir}\\qjs.exe" else null,
        legacyPlayer = WinApp.isLegacy,
        ytDlpRepo = if (WinApp.isLegacy) LEGACY_YT_DLP_REPO else UPSTREAM_YT_DLP_REPO,
    )
}

internal actual val desktopToolAssets: DesktopToolAssets get() = windowsToolAssets
