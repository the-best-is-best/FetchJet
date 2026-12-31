package com.michelle.raouf.fetch_jet.feature.queue_manager

import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask

/**
 * Priority first, then time added. The per-process sequence resolves ties between tasks
 * made during the same clock tick; the final ID comparison makes legacy IDs deterministic.
 * Both dispatch and the visible queue positions use this order.
 */
internal fun dueQueueOrder(
    pending: Collection<DownloadTask>,
    resuming: Collection<DownloadTask>,
    now: Long
): List<DownloadTask> = (
    pending.filter { it.scheduledAtMs <= now } +
        resuming.filter {
            it.scheduledAtMs <= now &&
                (it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.ERROR)
        }
    ).distinctBy { it.id }.sortedWith(
        compareByDescending<DownloadTask> { it.priority }
            .thenBy { it.createdAtEpochMs }
            .thenBy { it.id.removePrefix("task_").substringBefore('_').toLongOrNull() ?: Long.MAX_VALUE }
            .thenBy { it.id }
    )
