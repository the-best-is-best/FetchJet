package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.domain.model.DownloadErrorCategory
import com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * iOS HTTP engine that keeps the speed-limit semantics identical to desktop and Android.
 *
 * iOS offers two ways to download and they cannot be combined:
 *  - a background NSURLSession: continues while the app is suspended or killed, but the
 *    system performs the transfer and exposes NO rate limit;
 *  - an in-process socket (the shared Ktor engine): full control, global limit shared
 *    across tasks exactly like other platforms, but only while the app is in the foreground.
 *
 * So the engine is chosen per task when it is started:
 *  - speed limit active (global or per task) -> foreground engine with the limit applied;
 *  - a proxy, or a saved login for the task's site -> foreground engine (the background
 *    NSURLSession uses neither);
 *  - otherwise -> background engine.
 * A task stays with the engine that started it (their partial-file formats differ), so a
 * limit change applies to downloads started afterwards.
 */
class IosHybridHttpEngine(
    private val pathResolver: PathResolver,
    private val speedLimitProvider: (String) -> Long
) : HttpDownloadEngine {

    override val engineType: EngineType = EngineType.HTTP_DIRECT

    private val foreground = HttpChunkDownloader(
        pathResolver = pathResolver,
        speedLimitProvider = speedLimitProvider
    )
    override val supportsModelTransfers: Boolean get() = foreground.supportsModelTransfers
    private val background = IosBackgroundHttpEngine(pathResolver)

    private enum class Owner { FOREGROUND, BACKGROUND }

    private val owners = MutableStateFlow<Map<String, Owner>>(emptyMap())

    private val merged: StateFlow<Map<String, DownloadTask>> =
        MergedTasks(foreground.getAllTasksFlow(), background.getAllTasksFlow())

    override fun observeTask(taskId: String): Flow<DownloadTask> =
        merged.map { it[taskId] }.filterNotNull()

    override fun getAllTasksFlow(): StateFlow<Map<String, DownloadTask>> = merged

    override fun setDestination(taskId: String, destinationPath: String, fileName: String?) {
        foreground.setDestination(taskId, destinationPath, fileName)
        background.setDestination(taskId, destinationPath, fileName)
    }

    private fun DownloadTask.withContainerPath(): DownloadTask {
        if (!isModelTransfer || !modelRoot.startsWith("/var/") || !destinationPath.startsWith("/var/")) return this
        if (FileSystem.SYSTEM.canonicalize("/var".toPath()) != "/private/var".toPath()) return this
        return copy(modelRoot = "/private$modelRoot", destinationPath = "/private$destinationPath")
    }

    override fun enqueueTask(task: DownloadTask): DownloadTask =
        engineFor(task).enqueueTask(task.withContainerPath())

    private fun engineFor(task: DownloadTask): HttpDownloadEngine {
        if (task.isModelTransfer) {
            owners.update { it + (task.id to Owner.FOREGROUND) }
            return foreground
        }
        return engineFor(task.id, create = true, url = task.url, headers = task.requestHeaders)
    }

    override suspend fun start(task: DownloadTask): Result<Unit> {
        if (!task.isModelTransfer && moveUnauthenticatedTaskToForeground(task.id)) return foreground.resume(task.id)
        val engine = engineFor(task)
        if (engine === background && !canUseBackground(task)) return foregroundRequired(task.id)
        return engine.start(task.withContainerPath())
    }

    override suspend fun pause(taskId: String): Result<Unit> =
        engineFor(taskId, create = false).pause(taskId)

    override suspend fun resume(taskId: String): Result<Unit> {
        if (foreground.getAllTasksFlow().value[taskId]?.isModelTransfer == true) return foreground.resume(taskId)
        if (moveUnauthenticatedTaskToForeground(taskId)) return foreground.resume(taskId)
        val engine = engineFor(taskId, create = false)
        val task = engine.getAllTasksFlow().value[taskId]
        if (engine === background && task != null && !canUseBackground(task)) return foregroundRequired(taskId)
        return engine.resume(taskId)
    }

    private suspend fun moveUnauthenticatedTaskToForeground(taskId: String): Boolean {
        val task = background.getAllTasksFlow().value[taskId] ?: return false
        if (DownloadErrorClassifier.classify(task)?.category != DownloadErrorCategory.SIGN_IN_REQUIRED ||
            !hasSiteLogin(task.url) || hasBackgroundResumeData(taskId)
        ) return false

        foreground.enqueueTask(task.copy(downloadedBytes = 0, progress = 0f, chunks = emptyList(), restartHttpFromZero = true))
        owners.update { it + (taskId to Owner.FOREGROUND) }
        background.cancel(taskId)
        return true
    }

    private fun hasBackgroundResumeData(taskId: String): Boolean {
        val settings = pathResolver.getSettingsDirectory()
        return FileSystem.SYSTEM.exists(iosPendingDeliveryPath(settings, taskId).toPath()) ||
            FileSystem.SYSTEM.exists("$settings/$taskId.etag.resume".toPath()) ||
            FileSystem.SYSTEM.exists("$settings/$taskId.resume".toPath())
    }

    override suspend fun cancel(taskId: String): Result<Unit> {
        val r = engineFor(taskId, create = false).cancel(taskId)
        owners.update { it - taskId }
        return r
    }

    private fun engineFor(taskId: String, create: Boolean, url: String = "", headers: Map<String, String> = emptyMap()): HttpDownloadEngine {
        val owner = owners.value[taskId] ?: run {
            // Unknown task: whichever engine already holds it (after a relaunch), else decide.
            val existing = when {
                foreground.getAllTasksFlow().value.containsKey(taskId) -> Owner.FOREGROUND
                background.getAllTasksFlow().value.containsKey(taskId) -> Owner.BACKGROUND
                else -> null
            }
            // After a relaunch neither engine holds the task yet: the partial data on disk says
            // which engine was downloading it (their partial formats are not interchangeable).
            val onDisk = when {
                hasBackgroundResumeData(taskId) -> Owner.BACKGROUND
                FileSystem.SYSTEM.exists("${pathResolver.getTempDirectory()}/task_$taskId".toPath()) -> Owner.FOREGROUND
                else -> null
            }
            val decided = existing ?: onDisk
            ?: if (create && (speedLimitProvider(taskId) > 0L ||
                        backgroundNeedsForeground(com.michelle.raouf.fetch_jet.core.network.NetworkSettings.activeProxy().isOn,
                            hasSiteLogin(url), headers))
            ) Owner.FOREGROUND else Owner.BACKGROUND
            val prior = owners.getAndUpdate { if (taskId in it) it else it + (taskId to decided) }
            println(
                "IosHybrid: task $taskId -> $decided (existing=$existing onDisk=$onDisk create=$create limit=${speedLimitProvider(taskId)} " +
                        "proxy=${com.michelle.raouf.fetch_jet.core.network.NetworkSettings.activeProxy().isOn} login=${hasSiteLogin(url)} session=${backgroundNeedsForeground(false, false, headers)})"
            )
            prior[taskId] ?: decided
        }
        return if (owner == Owner.FOREGROUND) foreground else background
    }

    private fun canUseBackground(task: DownloadTask): Boolean =
        (!task.restartHttpFromZero && FileSystem.SYSTEM.exists(
            iosPendingDeliveryPath(pathResolver.getSettingsDirectory(), task.id).toPath()
        )) || !backgroundNeedsForeground(com.michelle.raouf.fetch_jet.core.network.NetworkSettings.activeProxy().isOn,
            hasSiteLogin(task.url), task.requestHeaders)

    private suspend fun foregroundRequired(taskId: String): Result<Unit> {
        background.pause(taskId)
        return Result.failure(IllegalStateException(
            "This download needs the foreground engine for its proxy or sign-in. Refresh the link or start again."))
    }

    private fun hasSiteLogin(url: String): Boolean {
        val host = url.substringAfter("://", "").substringBefore('/').substringBefore('?')
            .substringAfterLast('@').substringBefore(':')
        return host.isNotEmpty() &&
                (com.michelle.raouf.fetch_jet.core.network.NetworkSettings.loginFor(host) != null ||
                        com.michelle.raouf.fetch_jet.core.network.NetworkSettings.cookieFor(host) != null)
    }
}

@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
private class MergedTasks(
    private val foreground: StateFlow<Map<String, DownloadTask>>,
    private val background: StateFlow<Map<String, DownloadTask>>
) : StateFlow<Map<String, DownloadTask>> {
    override val value: Map<String, DownloadTask>
        get() = background.value + foreground.value

    override val replayCache: List<Map<String, DownloadTask>>
        get() = listOf(value)

    override suspend fun collect(collector: FlowCollector<Map<String, DownloadTask>>): Nothing {
        combine(foreground, background) { _, _ -> value }.distinctUntilChanged().collect(collector)
        awaitCancellation()
    }
}
