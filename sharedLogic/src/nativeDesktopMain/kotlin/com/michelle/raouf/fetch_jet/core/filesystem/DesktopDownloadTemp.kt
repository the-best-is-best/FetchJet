package com.michelle.raouf.fetch_jet.core.filesystem

import com.michelle.raouf.fetch_jet.platform.desktop.DesktopOs
import com.michelle.raouf.fetch_jet.platform.desktop.isDirectory
import com.michelle.raouf.fetch_jet.platform.desktop.join
import okio.Path.Companion.toPath

internal object DesktopDownloadTemp {
    private val previous = DesktopOs.readText(DesktopOs.join(DesktopPaths.settings(), "download-temp.txt"))
        ?.takeIf { it.isNotBlank() }

    fun forTask(taskId: String, destination: String?): String {
        val name = "task_$taskId"
        require(DesktopPaths.nameOf(name) == name)
        previous?.let { if (DesktopOs.isDirectory(DesktopOs.join(it, name))) return it }
        val default = DesktopPaths.temp()
        if (destination.isNullOrBlank() || DesktopOs.isDirectory(DesktopOs.join(default, name))) return default
        val local = DesktopOs.join(destination, ".FetchJetDownloads-${DesktopPaths.settings().hashCode().toUInt()}")
        if (DesktopOs.isDirectory(DesktopOs.join(local, name))) return local
        val volume = storageAt(destination.toPath()) ?: return default
        if (volume.id == storageAt(default.toPath())?.id) return default
        return if (PrivateFolder.ensure(local)) local else default
    }
}
