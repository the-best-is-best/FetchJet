package com.michelle.raouf.fetch_jet.core.notification

import kotlinx.coroutines.flow.MutableStateFlow

/** A request is not a running foreground service until Android promotes it. */
internal class ForegroundServiceLifecycle {
    private enum class Phase { IDLE, STARTING, RUNNING, STOP_PENDING, STOPPING, TIMED_OUT }
    private data class Status(
        val phase: Phase,
        val stoppedAfterTimeout: Boolean = false,
        val cleanupFinishedAfterTimeout: Boolean = false,
        val visibleAfterTimeout: Boolean = false,
    )
    private val idle = Status(Phase.IDLE)
    private val state = MutableStateFlow(idle)

    val running: Boolean get() = state.value.phase == Phase.RUNNING

    fun requestStart(): Boolean = state.compareAndSet(idle, Status(Phase.STARTING))

    /** Sticky restart may promote from IDLE; STOP_PENDING must stop after promotion. */
    fun foregroundPromoted(): Boolean {
        while (true) {
            val previous = state.value
            if (previous.phase == Phase.TIMED_OUT) return false
            val next = if (previous.phase == Phase.STOP_PENDING || previous.phase == Phase.STOPPING) Phase.STOPPING else Phase.RUNNING
            if (state.compareAndSet(previous, Status(next))) return next == Phase.RUNNING
        }
    }

    /** False means wait for the pending start to satisfy the foreground-start contract. */
    fun requestStop(): Boolean {
        while (true) {
            val previous = state.value
            val next = when (previous.phase) {
                Phase.STARTING, Phase.STOP_PENDING -> Status(Phase.STOP_PENDING)
                Phase.TIMED_OUT -> previous
                Phase.RUNNING, Phase.STOPPING -> Status(Phase.STOPPING)
                else -> idle
            }
            if (state.compareAndSet(previous, next)) {
                return previous.phase != Phase.STARTING && previous.phase != Phase.STOP_PENDING
            }
        }
    }

    /** True means timeout recovery just became safe and the queue may reopen. */
    fun ended(): Boolean = updateAfterTimeout(resetOther = true) { it.copy(stoppedAfterTimeout = true) }
    fun timedOut(): Boolean {
        while (true) {
            val previous = state.value
            if (previous.phase == Phase.TIMED_OUT) return false
            if (state.compareAndSet(previous, Status(Phase.TIMED_OUT))) return true
        }
    }
    fun timeoutCleanupFinished(): Boolean = updateAfterTimeout { it.copy(cleanupFinishedAfterTimeout = true) }
    fun foregroundVisible(): Boolean = updateAfterTimeout { it.copy(visibleAfterTimeout = true) }

    private inline fun updateAfterTimeout(resetOther: Boolean = false, change: (Status) -> Status): Boolean {
        while (true) {
            val previous = state.value
            if (previous.phase != Phase.TIMED_OUT) {
                if (!resetOther || state.compareAndSet(previous, idle)) return false
                continue
            }
            val updated = change(previous)
            val released = updated.stoppedAfterTimeout && updated.cleanupFinishedAfterTimeout && updated.visibleAfterTimeout
            if (state.compareAndSet(previous, if (released) idle else updated)) return released
        }
    }
}
