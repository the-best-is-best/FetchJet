@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.michelle.raouf.fetch_jet.core.filesystem

import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSFileSystemNumber
import platform.Foundation.NSNumber

internal actual fun volumeAt(directory: String): StorageVolume? {
    val info = NSFileManager.defaultManager.attributesOfFileSystemForPath(directory, error = null) ?: return null
    val device = info[NSFileSystemNumber] ?: return null
    val free = info[NSFileSystemFreeSize] as? NSNumber ?: return null
    return StorageVolume(device.toString(), free.longLongValue)
}
