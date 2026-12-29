package com.michelle.raouf.fetch_jet.feature.queue_manager

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.http_downloader.checkModelRequest
import com.michelle.raouf.fetch_jet.presentation.dashboard.ModelJobPlan
import com.michelle.raouf.fetch_jet.presentation.dashboard.ModelPicker
import io.ktor.http.encodeURLPathPart
import okio.Path.Companion.toPath

internal class DuplicateModelFile : IllegalStateException()

internal fun QueueManagerRepository.prepareModelTasks(plan: ModelJobPlan, folder: String): Map<String, DownloadTask> {
    // Revalidate at the storage boundary. Never reuse an existing directory or silently rename files.
    val picker = requireNotNull(ModelPicker.create(plan.repository, plan.revision, plan.files))
    require(picker.choices.all { it.bytes != null })
    require(plan.files.fold(0L) { sum, file ->
        val size = requireNotNull(file.bytes)
        require(size in 0..(Long.MAX_VALUE - sum))
        sum + size
    } == plan.totalBytes)
    require(plan.files.all { it.sha256 != null || it.gitBlob != null }) { "Missing model file integrity metadata" }
    val base = folder.ifBlank { pathResolver.getDownloadsDirectory() }.toPath(normalize = true)
    require(base.isAbsolute && AppFileSystem.metadata(base).isDirectory) { "Choose an existing downloads folder" }
    val id = generateUniqueTaskId()
    val root = AppFileSystem.canonicalize(base) / (plan.repository.substringAfter('/').take(50) + "-" +
        plan.revision.take(12) + "-" + id.substringAfterLast('_'))
    val now = nowEpochMs()
    val batch = plan.files.map { file ->
        val relative = file.name.split('/')
        require(relative.all { pathResolver.sanitizeFileName(it) == it }) { "Unsupported model file name" }
        val destination = relative.dropLast(1).fold(root) { dir, segment -> dir / segment }
        val encoded = relative.joinToString("/") { it.encodeURLPathPart() }
        val task = DownloadTask(
            id = generateUniqueTaskId(), status = DownloadStatus.QUEUED, engineType = EngineType.HTTP_DIRECT,
            url = "https://huggingface.co/${plan.repository}/resolve/${plan.revision}/$encoded",
            fileName = relative.last(), destinationPath = destination.toString(),
            createdAtEpochMs = now, totalBytes = requireNotNull(file.bytes),
            modelBytes = requireNotNull(file.bytes), modelRoot = root.toString(), modelRelative = file.name,
            modelBlob = file.gitBlob.orEmpty(), expectedChecksum = file.sha256?.let { "sha256:$it" },
            playlistId = "hf-$id", playlistTitle = "${plan.repository} · ${plan.revision.take(12)}"
        )
        task.checkModelRequest()
        check(!shouldStartHidden(task, folder, false) && !shouldStartHidden(task, task.destinationPath, false)) {
            "Choose a non-hidden folder for model files"
        }
        task
    }.associateBy { it.id }
    check(batch.size == plan.files.size && batch.keys.none { it in pendingTasks.value } &&
        getAllCurrentTasks().none { it.id in batch })
    val urls = batch.values.mapTo(mutableSetOf()) { it.url }
    if ((pendingTasks.value.values + getAllCurrentTasks()).any {
            it.url in urls && (it.status != DownloadStatus.COMPLETED ||
                AppFileSystem.exists(it.destinationPath.toPath() / it.fileName))
        }) throw DuplicateModelFile()
    AppFileSystem.createDirectory(root, mustCreate = true)
    return batch
}
