@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.michelle.raouf.fetch_jet.core.filesystem

import kotlinx.cinterop.*
import platform.linux.statvfs
import platform.posix.stat

internal actual fun volumeAt(directory: String): StorageVolume? = memScoped {
    val stats = alloc<statvfs>()
    if (statvfs(directory, stats.ptr) != 0) return null
    val file = alloc<stat>()
    if (stat(directory, file.ptr) != 0) return null
    StorageVolume(file.st_dev.toString(), stats.f_bavail.toLong() * stats.f_frsize.toLong())
}
