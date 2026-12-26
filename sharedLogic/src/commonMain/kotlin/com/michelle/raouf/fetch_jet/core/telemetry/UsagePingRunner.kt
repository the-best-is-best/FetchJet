package com.michelle.raouf.fetch_jet.core.telemetry

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex

/** Sender boundary: a disabled preference short-circuits even reading the installation ID. */
internal class UsagePingRunner(
    private val enabled: () -> Boolean,
    private val platform: () -> String?,
    private val day: () -> Long,
    private val read: () -> Pair<String?, Long>,
    private val newId: () -> String,
    private val post: suspend (String, String) -> Boolean,
    private val write: (String, Long) -> Unit,
) {
    private val mutex = Mutex()

    suspend fun sendIfDue() {
        if (!enabled() || !mutex.tryLock()) return
        try {
            if (!enabled()) return
            val target = platform() ?: return
            val today = day()
            val saved = read()
            if (saved.second == today || !enabled()) return
            val id = saved.first ?: newId()
            if (!enabled()) return
            val sent = post(id, target)
            if (enabled()) write(id, if (sent) today else saved.second)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        } finally {
            mutex.unlock()
        }
    }
}
