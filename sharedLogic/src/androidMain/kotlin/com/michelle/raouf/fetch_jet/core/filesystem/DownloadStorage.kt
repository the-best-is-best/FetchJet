package com.michelle.raouf.fetch_jet.core.filesystem

import android.os.StatFs
import android.system.Os

internal actual fun volumeAt(directory: String): StorageVolume? =
    StorageVolume(Os.stat(directory).st_dev.toString(), StatFs(directory).availableBytes)
