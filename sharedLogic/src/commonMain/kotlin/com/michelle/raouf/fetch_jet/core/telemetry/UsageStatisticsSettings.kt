package com.michelle.raouf.fetch_jet.core.telemetry

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.log.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okio.Path.Companion.toPath

/** Separate from the install ID; never send when stored consent cannot be read. */
internal fun decodeUsageStatisticsPreference(content: String?): Boolean =
    content?.trim()?.toBooleanStrictOrNull() ?: (content == null)

object UsageStatisticsSettings {
    private val file get() = "${PathResolver().getSettingsDirectory()}/usage-statistics-enabled".toPath()
    private val _enabled = MutableStateFlow(load())
    val enabled = _enabled.asStateFlow()
    private val _saveFailed = MutableStateFlow(false)
    val saveFailed = _saveFailed.asStateFlow()
    fun lastSaveFailed(): Boolean = _saveFailed.value

    fun currentEnabled(): Boolean = _enabled.value

    private fun load(): Boolean = try {
        decodeUsageStatisticsPreference(if (AppFileSystem.exists(file)) AppFileSystem.read(file) { readUtf8() } else null)
    } catch (_: Exception) {
        false
    }

    fun setEnabled(on: Boolean): Boolean {
        // Disabling applies immediately, even if storage fails. Enabling requires successful persistence.
        if (!on) _enabled.value = false
        return try {
            val target = file
            target.parent?.let { AppFileSystem.createDirectories(it) }
            val temporary = "$target.tmp".toPath()
            AppFileSystem.write(temporary) { writeUtf8(on.toString()) }
            AppFileSystem.atomicMove(temporary, target)
            _enabled.value = on
            _saveFailed.value = false
            true
        } catch (_: Exception) {
            _saveFailed.value = true
            AppLog.e("Could not persist usage statistics preference")
            false
        }
    }
}
