@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.michelle.raouf.fetch_jet.core.filesystem

import com.michelle.raouf.fetch_jet.platform.win.winFreeBytes
import com.michelle.raouf.fetch_jet.platform.win.winLongPath
import kotlinx.cinterop.*
import platform.windows.GetVolumeInformationW
import platform.windows.GetVolumePathNameW

internal actual fun volumeAt(directory: String): StorageVolume? = memScoped {
    val available = winFreeBytes(directory) ?: return null
    val path = allocArray<UShortVar>(32768)
    if (GetVolumePathNameW(winLongPath(directory), path, 32768u) == 0) return null
    val root = path.toKStringFromUtf16()
    val name = allocArray<UShortVar>(64)
    val fs = if (GetVolumeInformationW(root, null, 0u, null, null, null, name, 64u) != 0)
        name.toKStringFromUtf16().uppercase() else ""
    StorageVolume(root.uppercase(), available, if (fs == "FAT32" || fs == "FAT") 0xffffffffL else Long.MAX_VALUE)
}
