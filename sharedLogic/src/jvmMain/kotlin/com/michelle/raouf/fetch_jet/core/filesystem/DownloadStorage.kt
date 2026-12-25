package com.michelle.raouf.fetch_jet.core.filesystem

import java.io.File
import java.nio.file.Files

internal actual fun volumeAt(directory: String): StorageVolume? {
    val store = Files.getFileStore(File(directory).toPath())
    return StorageVolume(store.toString(), store.usableSpace,
        if (store.type().equals("FAT32", true)) 0xffffffffL else Long.MAX_VALUE)
}
