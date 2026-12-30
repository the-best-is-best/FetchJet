package com.michelle.raouf.fetch_jet.feature.archive_extract

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.storageAt
import com.michelle.raouf.fetch_jet.core.filesystem.StorageVolume
import com.michelle.raouf.fetch_jet.core.filesystem.markExecutable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.BufferedSource
import okio.Path
import okio.Path.Companion.toPath
import okio.Source
import okio.buffer
import okio.use

enum class ArchiveKind(val external: Boolean = false) { ZIP, TAR, TAR_GZ, TAR_XZ, GZ, XZ, SEVEN_Z(true), RAR(true), SPLIT_ZIP(true) }

enum class ExtractPlace { SMART, ALWAYS_FOLDER, NEXT_TO_ARCHIVE }

class ExtractLimits(
    val maxFiles: Int = 100_000,
    val maxBytes: Long = 64L * 1024 * 1024 * 1024,
    val ratioGuardFrom: Long = 4L * 1024 * 1024 * 1024,
    val maxRatio: Long = 2000,
)

class ExtractResult(
    val files: Int,
    val bytes: Long,
    val skipped: List<String>,
    val destination: String,
    val items: List<String> = listOf(destination),
)

object ArchiveExtractor {
    private val RESERVED_NAMES = setOf("CON", "PRN", "AUX", "NUL", "CLOCK$", "CONIN$", "CONOUT$") +
        "0123456789¹²³".flatMap { listOf("COM$it", "LPT$it") }

    private fun unsafeArchiveComponent(part: String): Boolean =
        part == ".." || ':' in part || part.endsWith(' ') || (part != "." && part.endsWith('.')) ||
            part.any { it.code < 32 || it.code == 127 } ||
            part.substringBefore('.').trimEnd(' ').uppercase() in RESERVED_NAMES

    private val SUFFIXES = listOf(
        ".tar.gz" to ArchiveKind.TAR_GZ,
        ".tgz" to ArchiveKind.TAR_GZ,
        ".tar.xz" to ArchiveKind.TAR_XZ,
        ".txz" to ArchiveKind.TAR_XZ,
        ".zip" to ArchiveKind.ZIP,
        ".tar" to ArchiveKind.TAR,
        ".gz" to ArchiveKind.GZ,
        ".xz" to ArchiveKind.XZ,
        ".7z" to ArchiveKind.SEVEN_Z,
        ".rar" to ArchiveKind.RAR,
    )

    private val VOLUME = Regex("""^(.*)(\.(7z|zip)\.(\d{3})|\.part(\d+)\.rar|\.z(\d{2,})|\.r(\d{2,}))$""", RegexOption.IGNORE_CASE)

    const val MISSING_PART = "a part of this split archive is missing"

    fun isVolume(fileName: String): Boolean = VOLUME.matches(fileName)

    fun volumeNumber(fileName: String): Int? {
        val m = VOLUME.matchEntire(fileName) ?: return null
        return when {
            m.groupValues[4].isNotEmpty() -> m.groupValues[4].toIntOrNull()
            m.groupValues[5].isNotEmpty() -> m.groupValues[5].toIntOrNull()
            m.groupValues[6].isNotEmpty() -> m.groupValues[6].toIntOrNull()
            m.groupValues[7].isNotEmpty() -> m.groupValues[7].toIntOrNull()?.plus(1)
            else -> null
        }
    }

    fun volumeSet(fileName: String): String? {
        val m = VOLUME.matchEntire(fileName) ?: return null
        val kind = when {
            m.groupValues[3].isNotEmpty() -> m.groupValues[3].lowercase()
            m.groupValues[6].isNotEmpty() -> "zip"
            else -> "rar"
        }
        return m.groupValues[1].lowercase() + "|" + kind
    }

    fun kindOf(fileName: String): ArchiveKind? {
        val m = VOLUME.matchEntire(fileName)
        if (m != null) {
            if (volumeNumber(fileName) != 1) return null
            return when {
                m.groupValues[3].equals("7z", true) -> ArchiveKind.SEVEN_Z
                m.groupValues[3].equals("zip", true) || m.groupValues[6].isNotEmpty() -> ArchiveKind.SPLIT_ZIP
                else -> ArchiveKind.RAR
            }
        }
        val lower = fileName.lowercase()
        return SUFFIXES.firstOrNull { lower.endsWith(it.first) }?.second
    }

    fun baseName(fileName: String): String {
        VOLUME.matchEntire(fileName)?.let { return it.groupValues[1].ifBlank { fileName } }
        val lower = fileName.lowercase()
        val suffix = SUFFIXES.firstOrNull { lower.endsWith(it.first) }?.first ?: return fileName
        return fileName.dropLast(suffix.length).ifBlank { fileName }
    }

    fun safeParts(name: String): List<String>? {
        val unified = name.replace('\\', '/')
        if (unified.isEmpty() || unified.startsWith("/") || unified.any { it.code == 0 }) return null
        if (unified.length >= 2 && unified[1] == ':' && unified[0].isLetter()) return null
        val parts = ArrayList<String>()
        for (part in unified.split('/')) {
            if (part.isEmpty() || part == ".") continue
            if (unsafeArchiveComponent(part)) return null
            val cleaned = part.map { if (it.code < 32 || it in "<>:\"|?*") '_' else it }.joinToString("").trimEnd(' ', '.')
            if (cleaned.isEmpty() || unsafeArchiveComponent(cleaned)) return null
            parts.add(cleaned)
        }
        return parts.ifEmpty { null }
    }

    private fun uniquePath(parent: Path, name: String): Path {
        var candidate = parent / name
        if (!AppFileSystem.exists(candidate)) return candidate
        val cut = name.lastIndexOf('.')
        val stem = if (cut > 0) name.substring(0, cut) else name
        val ext = if (cut > 0) name.substring(cut) else ""
        var n = 1
        while (true) {
            candidate = parent / "$stem ($n)$ext"
            if (!AppFileSystem.exists(candidate)) return candidate
            n++
        }
    }

    private class CountingSource(private val upstream: Source, private val total: Long, private val report: (Float) -> Unit) : Source {
        private var read = 0L

        override fun read(sink: okio.Buffer, byteCount: Long): Long {
            val n = upstream.read(sink, byteCount)
            if (n > 0 && total > 0) {
                read += n
                report((read.toFloat() / total).coerceIn(0f, 1f))
            }
            return n
        }

        override fun timeout() = upstream.timeout()
        override fun close() = upstream.close()
    }

    private class Run(
        val limits: ExtractLimits,
        val archiveSize: Long,
        val root: Path,
        val onProgress: (Float) -> Unit,
        val storageLookup: (Path) -> StorageVolume?,
    ) {
        fun checkSpace(path: Path, required: Long, largest: Long) {
            val volume = storageLookup(path) ?: return
            if (largest > volume.maxFile) throw ArchiveException(
                "Cannot extract: a file needs ${spaceText(largest)}, but the destination supports files up to ${spaceText(volume.maxFile)}."
            )
            val available = volume.available.coerceAtLeast(0L)
            if (required > available) throw ArchiveException(
                "Not enough free space to extract. Required: ${spaceText(required)}; available: ${spaceText(available)}; free another ${spaceText(required - available)}."
            )
        }
        var progressTotal = 0L
        var files = 0
        var bytes = 0L
        val skipped = ArrayList<String>()
        val made = HashSet<Path>()

        fun reset() {
            files = 0
            bytes = 0L
            skipped.clear()
            made.clear()
        }

        fun folder(path: Path) {
            if (made.add(path)) AppFileSystem.createDirectories(path)
        }

        fun externalDirectory(parts: List<String>): Path {
            var target = root
            for (part in parts) {
                target /= part
                val existing = AppFileSystem.metadataOrNull(target)
                if (existing != null && (!existing.isDirectory || existing.symlinkTarget != null)) {
                    throw ArchiveException("the archive contains a conflicting output path")
                }
                folder(target)
            }
            return target
        }

        suspend fun write(parts: List<String>, source: Source, declared: Long, expectedCrc: Long?, executable: Boolean = false, exclusive: Boolean = false) {
            if (files >= limits.maxFiles) throw ArchiveException("the archive holds too many files")
            val target = if (exclusive) externalDirectory(parts.dropLast(1)) else {
                var parent = root
                for (i in 0 until parts.size - 1) parent /= parts[i]
                folder(parent)
                parent
            }
            if (declared > 0) checkSpace(target, declared, declared)
            val file = target / parts.last()
            val crc = Crc32()
            var written = 0L
            val chunk = ByteArray(65536)
            val input = source.buffer()
            var complete = false
            try {
                AppFileSystem.sink(file, mustCreate = exclusive).buffer().use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(chunk)
                        if (read < 0) break
                        written += read
                        bytes += read
                        if (declared >= 0 && written > declared) throw ArchiveException("the archive is damaged (a file is larger than it says)")
                        if (bytes > limits.maxBytes) throw ArchiveException("the archive is larger than the limit")
                        if (bytes > limits.ratioGuardFrom && archiveSize > 0 && bytes / archiveSize > limits.maxRatio) {
                            throw ArchiveException("the archive expands too much (it looks like a zip bomb)")
                        }
                        crc.update(chunk, 0, read)
                        out.write(chunk, 0, read)
                        if (progressTotal > 0) onProgress((bytes.toFloat() / progressTotal).coerceIn(0f, 1f))
                    }
                }
                if (declared >= 0 && written != declared) throw ArchiveException("the archive is damaged (a file is smaller than it says)")
                if (expectedCrc != null && crc.result() != expectedCrc) throw ArchiveException("the file ${parts.last()} is damaged (checksum mismatch)")
                complete = true
                if (executable) runCatching { markExecutable(file.toString()) }
            } finally {
                input.close()
                if (!complete) try {
                    AppFileSystem.delete(file)
                } catch (_: Throwable) {
                }
            }
            files++
        }
    }

    suspend fun extract(
        archive: Path,
        limits: ExtractLimits = ExtractLimits(),
        password: String? = null,
        place: ExtractPlace = ExtractPlace.SMART,
        onProgress: (Float) -> Unit = {},
    ): ExtractResult = extractWithStorage(archive, limits, password, place, ::storageAt, onProgress = onProgress)

    internal suspend fun extractWithStorage(
        archive: Path,
        limits: ExtractLimits = ExtractLimits(),
        password: String? = null,
        place: ExtractPlace = ExtractPlace.SMART,
        storageLookup: (Path) -> StorageVolume?,
        externalAccess: ExternalArchiveAccess = platformExternalArchiveAccess,
        onProgress: (Float) -> Unit = {},
    ): ExtractResult {
        val name = archive.name
        val kind = kindOf(name) ?: throw ArchiveException("this kind of file cannot be extracted")
        val parent = archive.parent ?: throw ArchiveException("the archive has no folder")
        val base = baseName(name)
        val work = uniquePath(parent, ".$base.fetchjet-extract")
        AppFileSystem.createDirectories(work)
        val size = AppFileSystem.metadata(archive).size ?: 0L
        val run = Run(limits, size, work, onProgress, storageLookup)
        try {
            when (kind) {
                ArchiveKind.SEVEN_Z, ArchiveKind.RAR, ArchiveKind.SPLIT_ZIP -> external(archive, work, password, run, externalAccess)
                ArchiveKind.ZIP -> try {
                    if (password != null && externalAccess.available()) external(archive, work, password, run, externalAccess) else extractZip(archive, run)
                } catch (e: ArchivePasswordException) {
                    if (!externalAccess.available()) throw ArchiveException("this zip file has a password: install 7-Zip from 7-zip.org to open it")
                    AppFileSystem.deleteRecursively(work, mustExist = false)
                    AppFileSystem.createDirectories(work)
                    run.reset()
                    external(archive, work, password, run, externalAccess)
                }
                ArchiveKind.TAR -> extractTar(counted(archive, size, onProgress).buffer(), run)
                ArchiveKind.TAR_GZ -> extractTar(GzipSource(counted(archive, size, onProgress).buffer()).buffer(), run)
                ArchiveKind.TAR_XZ -> extractTar(XzSource(counted(archive, size, onProgress).buffer()).buffer(), run)
                ArchiveKind.GZ -> single(GzipSource(counted(archive, size, onProgress).buffer()), base, run)
                ArchiveKind.XZ -> single(XzSource(counted(archive, size, onProgress).buffer()), base, run)
            }
            if (run.files == 0 && run.made.isEmpty()) throw ArchiveException("the archive is empty")
            val top = AppFileSystem.list(work)
            val moved = ArrayList<Path>()
            val destination = when {
                place == ExtractPlace.NEXT_TO_ARCHIVE -> {
                    for (item in top) moved += uniquePath(parent, item.name).also { AppFileSystem.atomicMove(item, it) }
                    parent
                }

                top.size == 1 && place == ExtractPlace.SMART ->
                    uniquePath(parent, top[0].name).also { AppFileSystem.atomicMove(top[0], it); moved += it }

                else -> uniquePath(parent, base).also { AppFileSystem.atomicMove(work, it); moved += it }
            }
            try {
                AppFileSystem.deleteRecursively(work, mustExist = false)
            } catch (_: Throwable) {
            }
            return ExtractResult(run.files, run.bytes, run.skipped, destination.toString(), moved.map { it.toString() })
        } catch (e: Throwable) {
            try {
                AppFileSystem.deleteRecursively(work, mustExist = false)
            } catch (_: Throwable) {
            }
            throw when (e) {
                is ArchiveException, is kotlinx.coroutines.CancellationException -> e
                is okio.EOFException -> ArchiveException("the archive ends too early")
                else -> ArchiveException(e.message ?: "extraction failed")
            }
        }
    }

    private fun externalParts(name: String): List<String>? {
        val parts = safeParts(name) ?: return null
        val original = name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        // Never silently rename an externally listed file.
        return parts.takeIf { it == original }
    }

    internal fun checkListing(entries: List<ExternalEntry>, limits: ExtractLimits): Long {
        var files = 0
        var bytes = 0L
        val declared = HashSet<String>()
        val filePaths = HashSet<String>()
        val directories = HashSet<String>()
        for (entry in entries) {
            if (entry.isLink) throw ArchiveException("the archive holds a link (" + entry.path.take(120) + "): it is not extracted")
            val parts = externalParts(entry.path)
                ?: throw ArchiveException("the archive holds an unsafe path (" + entry.path.take(120) + "): it is not extracted")
            val keys = parts.map { it.lowercase() }
            val key = keys.joinToString("/")
            if (!declared.add(key)) throw ArchiveException("the archive contains duplicate or colliding paths")
            for (i in 1 until keys.size) {
                val parent = keys.take(i).joinToString("/")
                if (parent in filePaths) throw ArchiveException("the archive contains a file and folder with conflicting paths")
                directories.add(parent)
            }
            if (entry.isDirectory) {
                if (key in filePaths) throw ArchiveException("the archive contains a file and folder with conflicting paths")
                directories.add(key)
                continue
            }
            if (key in directories) throw ArchiveException("the archive contains a file and folder with conflicting paths")
            filePaths.add(key)
            files++
            if (entry.size !in 0L..(limits.maxBytes - bytes)) throw ArchiveException("invalid archive entry size")
            bytes += entry.size
            if (files > limits.maxFiles) throw ArchiveException("the archive holds too many files")
            if (bytes > limits.maxBytes) throw ArchiveException("the archive is larger than the limit")
        }
        return bytes
    }

    internal fun isSafeEntryPath(name: String): Boolean = externalParts(name) != null

    private suspend fun external(archive: Path, work: Path, password: String?, run: Run, access: ExternalArchiveAccess) {
        val entries = access.list(archive.toString(), password)
        val bytes = checkListing(entries, run.limits)
        run.checkSpace(work, bytes, entries.filterNot { it.isDirectory }.maxOfOrNull { it.size } ?: 0L)
        run.progressTotal = bytes
        for (entry in entries) {
            currentCoroutineContext().ensureActive()
            val parts = externalParts(entry.path) ?: throw ArchiveException("unsafe external archive entry")
            if (entry.isDirectory) {
                run.externalDirectory(parts)
                continue
            }
            // The archiver writes stdout only; FetchJet owns each output path and verifies
            // every byte against size, quota, ratio and CRC before publishing the staging tree.
            access.stream(archive.toString(), entry, password) { source ->
                run.write(parts, source, entry.size, entry.crc, entry.executable, exclusive = true)
            }
        }
        var filesSeen = 0
        var bytesSeen = 0L
        for (path in AppFileSystem.listRecursively(work).toList()) {
            val meta = AppFileSystem.metadataOrNull(path)
                ?: throw ArchiveException("an extracted file disappeared")
            if (meta.symlinkTarget != null) throw ArchiveException("an extracted link was rejected")
            if (meta.isDirectory) continue
            if (!meta.isRegularFile) throw ArchiveException("an extracted entry is not a regular file")
            val size = meta.size ?: throw ArchiveException("invalid extracted entry size")
            if (++filesSeen > run.limits.maxFiles || size !in 0L..(run.limits.maxBytes - bytesSeen)) {
                throw ArchiveException("the archive exceeds the extraction limit")
            }
            bytesSeen += size
        }
        if (filesSeen != run.files || bytesSeen != run.bytes || bytesSeen != bytes) {
            throw ArchiveException("the extracted files do not match the verified archive listing")
        }
    }

    private fun spaceText(bytes: Long): String {
        val unit = when {
            bytes >= (1L shl 30) -> (1L shl 30) to "GiB"
            bytes >= (1L shl 20) -> (1L shl 20) to "MiB"
            bytes >= (1L shl 10) -> (1L shl 10) to "KiB"
            else -> return "$bytes bytes"
        }
        val (divisor, label) = unit
        return "${bytes / divisor}.${(bytes % divisor) * 10 / divisor} $label ($bytes bytes)"
    }

    private fun counted(archive: Path, size: Long, onProgress: (Float) -> Unit): Source =
        CountingSource(AppFileSystem.source(archive), size, onProgress)

    private suspend fun single(source: Source, base: String, run: Run) {
        val parts = safeParts(base) ?: listOf("file")
        run.write(parts, source, -1, null)
    }

    private suspend fun extractTar(source: BufferedSource, run: Run) {
        source.use {
            val reader = TarReader(source)
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = reader.next() ?: break
                val parts = safeParts(entry.name)
                if (parts == null) {
                    run.skipped.add(entry.name)
                    continue
                }
                if (entry.isDirectory) {
                    var dir = run.root
                    for (part in parts) dir = dir / part
                    run.folder(dir)
                } else if (entry.isFile) {
                    val sink = okio.Buffer()
                    val piece = object : Source {
                        override fun read(sink: okio.Buffer, byteCount: Long): Long {
                            val n = reader.copyTo(sink, minOf(byteCount, 65536L))
                            return if (n == 0L) -1 else n
                        }

                        override fun timeout() = source.timeout()
                        override fun close() {}
                    }
                    run.write(parts, piece, entry.size, null, entry.executable)
                    sink.clear()
                } else {
                    run.skipped.add(entry.name)
                }
            }
        }
    }

    private suspend fun extractZip(archive: Path, run: Run) {
        AppFileSystem.openReadOnly(archive).use { handle ->
            val reader = ZipReader(handle)
            val entries = reader.entries()
            // Inspect the complete central directory before opening an output file.
            var total = 0L
            var largest = 0L
            var count = 0
            for (entry in entries) {
                currentCoroutineContext().ensureActive()
                if (entry.encrypted) throw ArchivePasswordException(wrong = false)
                if (entry.isDirectory || entry.isLink || safeParts(entry.name) == null) continue
                if (++count > run.limits.maxFiles) throw ArchiveException("the archive holds too many files")
                if (entry.size < 0L || entry.size > run.limits.maxBytes - total) {
                    throw ArchiveException("the archive is larger than the limit")
                }
                total += entry.size
                largest = maxOf(largest, entry.size)
            }
            run.checkSpace(run.root, total, largest)
            run.progressTotal = total
            for (entry in entries) {
                currentCoroutineContext().ensureActive()
                if (entry.encrypted) throw ArchivePasswordException(wrong = false)
                val parts = safeParts(entry.name)
                if (parts == null || entry.isLink) {
                    run.skipped.add(entry.name)
                    continue
                }
                if (entry.isDirectory) {
                    var dir = run.root
                    for (part in parts) dir = dir / part
                    run.folder(dir)
                    continue
                }
                run.write(parts, reader.open(entry), entry.size, entry.crc, entry.executable)
            }
        }
    }
}
