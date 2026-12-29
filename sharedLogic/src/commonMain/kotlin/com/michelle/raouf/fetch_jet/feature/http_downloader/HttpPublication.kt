package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.util.hashFileHex
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.feature.hidden.retargetFinal
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.ByteString.Companion.encodeUtf8
import okio.Path
import okio.use
import okio.Path.Companion.toPath

internal suspend fun localDigest(path: Path): String {
    val context = currentCoroutineContext()
    return checkNotNull(hashFileHex(path, "sha256") { context.ensureActive() })
}

internal class DestinationCopy(private val from: Path, private val target: Path, private val digest: String) {
    private val journal = "$from.copy-journal".toPath()
    private val dir = requireNotNull(target.parent)

    private fun key(name: String) = "$digest|$target|$name".encodeUtf8().sha256().hex()

    fun record(staged: Path) {
        require(staged.parent == dir && staged != target)
        val tmp = "$journal.tmp".toPath()
        val bytes = (staged.name + "|" + key(staged.name)).encodeToByteArray()
        AppFileSystem.openReadWrite(tmp).use {
            it.resize(0)
            it.write(0, bytes, 0, bytes.size)
            it.flush()
        }
        AppFileSystem.atomicMove(tmp, journal)
    }

    suspend fun recover(size: Long): Boolean {
        val info = AppFileSystem.metadataOrNull(journal) ?: return false
        if ((info.size ?: 0L) !in 1L..160L) return false
        val record = AppFileSystem.read(journal) { readUtf8() }
        val name = record.substringBefore('|')
        if (!name.matches(Regex("[.]fetchjet--?[0-9]{1,19}[.]fjcopy")) || record != name + "|" + key(name)) return false
        val staged = dir / name
        check(!name.equals(target.name, ignoreCase = true))
        val meta = AppFileSystem.metadataOrNull(staged)
        if (meta == null) {
            val existing = AppFileSystem.metadataOrNull(target)
            return existing?.isRegularFile == true && existing.symlinkTarget == null && existing.size == size &&
                localDigest(target) == digest
        }
        val length = checkNotNull(meta.size)
        check(meta.isRegularFile && meta.symlinkTarget == null && length in 0L..size &&
            rangeHash(staged, 0, length) == rangeHash(from, 0, length)) {
            "Interrupted destination copy changed. Files preserved."
        }
        currentCoroutineContext().ensureActive()
        AppFileSystem.delete(staged, mustExist = true)
        return false
    }
}

private fun DownloadTask.publicationKey() =
    "$id|$url|$expectedChecksum".encodeUtf8().sha256().hex()

internal suspend fun HttpChunkDownloader.publishVerified(
    taskId: String, cache: String, single: Boolean, destination: Path, size: Long, result: IntegrityResult
): Path {
    val task = checkNotNull(tasksState.value[taskId])
    val file = (if (single) "$cache.part" else cache).toPath()
    check(AppFileSystem.metadata(file).size == size) { "Unexpected local file size" }
    val digest = try {
        checkNotNull(hashFileHex(file, "sha256", stepProgress(taskId, STEP_CHECKING_FILE, size)))
    } finally {
        reportIntegrityStep(taskId, null)
    }
    task.checkModelFile(file, size)
    if (task.isModelTransfer) {
        if (task.expectedChecksum != null && task.expectedChecksum != "sha256:$digest")
            throw ChecksumMismatchException("sha256")
        task.checkModelPath(destination)
        check(AppFileSystem.metadataOrNull(destination) == null) { "Model destination already exists" }
    }
    val tmp = "$cache.assembled.tmp".toPath()
    val data = listOf(task.publicationKey(), single, size, digest, result.verified, result.note != null)
        .joinToString("|").encodeToByteArray()
    AppFileSystem.openReadWrite(tmp).use {
        it.resize(0)
        it.write(0, data, 0, data.size)
        it.flush()
    }
    AppFileSystem.atomicMove(tmp, "$cache.assembled".toPath())
    val target = if (task.isModelTransfer) destination else retargetFinal(tasksState.value[taskId]?.destinationPath, destination)
    return publishToFolder(taskId, file, target, digest)
}

private suspend fun HttpChunkDownloader.publishToFolder(taskId: String, file: Path, target: Path, digest: String): Path {
    var last = -1
    return try {
        val task = checkNotNull(tasksState.value[taskId])
        copyIntoPlace(file, target, digest, model = task.takeIf { it.isModelTransfer }) { done, size ->
            val percent = if (size > 0L) (done.toDouble() * 100 / size).toInt() else 0
            if (percent != last) {
                last = percent
                reportIntegrityStep(taskId, "Saving to folder", percent / 100f)
            }
        }
    } finally {
        reportIntegrityStep(taskId, null)
    }
}

internal suspend fun HttpChunkDownloader.retryPublication(task: DownloadTask, cache: String): Boolean {
    val marker = "$cache.assembled".toPath()
    if (!AppFileSystem.exists(marker)) return false
    val fields = AppFileSystem.read(marker) { readUtf8() }.split('|')
    check(fields.size == 6 && fields[0] == task.publicationKey()) { "Saved download identity changed" }
    val size = fields[2].toLong()
    val file = (if (fields[1].toBooleanStrict()) "$cache.part" else cache).toPath()
    val name = claimFileName(task.id, cache.toPath().name)
    val target = retargetFinal(tasksState.value[task.id]?.destinationPath, task.destinationPath.toPath() / name)
    val pending = AppFileSystem.exists(file)
    val source = if (pending) file else target
    check(AppFileSystem.metadataOrNull(source)?.size == size && localDigest(source) == fields[3]) {
        "Saved download is missing or changed"
    }
    if (task.modelBytes >= 0) {
        task.checkModelPath(target)
        task.checkModelFile(source, size)
        if (pending) check(AppFileSystem.metadataOrNull(target) == null) { "Model destination already exists" }
    }
    checkAssembledFile(task.id, source, name, null)
    val saved = if (pending) publishToFolder(task.id, source, target, fields[3]) else target
    updateTaskState(task.id) {
        it.copy(fileName = saved.name, status = DownloadStatus.COMPLETED, progress = 1f,
            downloadedBytes = size, totalBytes = size, downloadSpeedBytesPerSec = 0L,
            checksumVerified = fields[4].toBooleanStrictOrNull(), chunks = emptyList(),
            currentStepText = if (fields[5].toBooleanStrict()) NOTE_ARCHIVE_DAMAGED else null)
    }
    file.parent?.let { deleteRecursively(it) }
    return true
}

internal fun restoreRepairBackups(cache: String) {
    val base = cache.toPath()
    val dir = base.parent ?: return
    if (!AppFileSystem.exists(dir)) return
    val prefix = "${base.name}.part"
    for (path in AppFileSystem.list(dir)) {
        val name = path.name
        if (!name.startsWith(prefix) || !name.endsWith(".bak")) continue
        if (name.removePrefix(prefix).removeSuffix(".bak").toIntOrNull() == null) continue
        AppFileSystem.atomicMove(path, dir / name.removeSuffix(".bak"))
    }
}
