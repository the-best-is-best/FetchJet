package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.platform.desktop.DesktopOs
import com.michelle.raouf.fetch_jet.platform.desktop.runProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

internal actual suspend fun inspectExternalGalleryAlbum(source: GalleryAlbumSource): MediaPlaylist? =
    withContext(Dispatchers.IO) {
        val approval = galleryCliApproval(
            DesktopOs.getEnv("FETCHJET_GALLERY_DL_APPROVED"),
            DesktopOs.getEnv("FETCHJET_GALLERY_DL_PATH"),
            DesktopOs.getEnv("FETCHJET_GALLERY_DL_SHA256"),
        ) ?: return@withContext null
        verifiedGalleryAlbum(source, approval, ::galleryCliHashMatches) { command, timeout ->
            val result = DesktopOs.runProcess(command, environment = galleryCliEnvironment,
                stdinBytes = byteArrayOf(), timeoutMs = timeout, maxOutputBytes = GALLERY_CLI_OUTPUT_LIMIT)
            GalleryToolOutput(result.stdout, result.stderr, result.exitCode, result.timedOut, result.outputOverflow)
        }
    }
