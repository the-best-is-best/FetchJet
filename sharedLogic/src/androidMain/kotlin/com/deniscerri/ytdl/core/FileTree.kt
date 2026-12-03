package com.deniscerri.ytdl.core

import android.system.Os
import android.system.OsConstants
import java.io.File

internal fun File.deleteTree(): Boolean {
    val link = runCatching { OsConstants.S_ISLNK(Os.lstat(path).st_mode) }.getOrDefault(false)
    if (!link && isDirectory) listFiles()?.forEach { it.deleteTree() }
    return delete()
}
