/*
 * This file is derived from YTDLnis (https://github.com/deniscerri/ytdlnis),
 * Copyright (C) Denis Çerri and contributors, licensed under the GNU General Public License v3.0.
 * Modified for FetchJet (Copyright (C) 2026 Michelle Raouf). FetchJet as a whole is distributed
 * under the GNU General Public License v3.0 or later; see the LICENSE file in the repository root.
 */
package com.deniscerri.ytdl.core

import android.system.Os
import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.feature.archive_extract.ZipReader
import okio.Path.Companion.toPath
import okio.buffer
import java.io.File
import java.io.IOException

object ZipUtils {
    fun unzip(sourceFile: File, targetDirectory: File) {
        AppFileSystem.openReadOnly(sourceFile.absolutePath.toPath()).use { handle ->
            val reader = ZipReader(handle)
            for (entry in reader.entries()) {
                val entryDestination = File(targetDirectory, entry.name)
                // prevent zipSlip
                if (!entryDestination.canonicalPath.startsWith(targetDirectory.canonicalPath + File.separator)) {
                    throw IllegalAccessException("Entry is outside of the target dir: " + entry.name)
                }
                if (entry.isDirectory) {
                    entryDestination.mkdirs()
                } else if (entry.isLink) {
                    val symlink = reader.open(entry).buffer().use { it.readUtf8() }
                    Os.symlink(symlink, entryDestination.absolutePath)
                } else {
                    entryDestination.parentFile?.mkdirs()
                    val written = reader.open(entry).buffer().use { source ->
                        entryDestination.outputStream().use { out -> source.inputStream().copyTo(out) }
                    }
                    if (written != entry.size) throw IOException("Entry is cut short: " + entry.name)
                }
            }
        }
    }
}
