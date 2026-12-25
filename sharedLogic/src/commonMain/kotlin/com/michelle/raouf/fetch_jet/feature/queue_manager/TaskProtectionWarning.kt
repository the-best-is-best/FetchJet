package com.michelle.raouf.fetch_jet.feature.queue_manager

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.log.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okio.Path

/** A non-secret recovery marker, persisted until the affected task data is usable again. */
internal class TaskProtectionWarning(private val marker: Path) {
    private var persisted: Boolean? = runCatching { AppFileSystem.exists(marker) }.getOrNull()
    private val state = MutableStateFlow(persisted == true)
    val active = state.asStateFlow()

    // QueueManagerRepository serializes calls under persistenceLock.
    fun record(required: Boolean) {
        state.value = required
        if (persisted == required) return
        try {
            if (required) {
                marker.parent?.let { AppFileSystem.createDirectories(it) }
                AppFileSystem.write(marker) { writeUtf8("1") }
            } else AppFileSystem.delete(marker, mustExist = false)
            persisted = required
        } catch (_: Exception) {
            AppLog.e("Could not persist secure storage warning")
        }
    }
}
