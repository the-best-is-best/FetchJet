package com.michelle.raouf.fetch_jet.feature.archive_extract

import com.michelle.raouf.fetch_jet.core.log.AppLog
import com.michelle.raouf.fetch_jet.platform.desktop.DesktopOs
import com.michelle.raouf.fetch_jet.platform.desktop.exists
import com.michelle.raouf.fetch_jet.platform.desktop.nativePath
import com.michelle.raouf.fetch_jet.platform.desktop.runForOutput
import com.michelle.raouf.fetch_jet.platform.desktop.runProcess

import kotlin.concurrent.AtomicInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.Source
import okio.Timeout

private const val LIST_OUTPUT_LIMIT = 64 * 1024 * 1024
private const val DIAGNOSTIC_LIMIT = 128 * 1024
private val VERSION = Regex("""7-Zip\D*?(?:\[\d+]\s*)?(\d{1,2})\.(\d{2})""")
private const val NO_PASSWORD = "fetchjet-no-password-1f8a"
private const val SAFE_MAJOR = 25

internal fun externalArchiverVersion(output: String?): Pair<Int, Int>? = output?.let { VERSION.find(it) }
    ?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }

internal fun safeExternalArchiverVersion(version: Pair<Int, Int>?): Boolean =
    (version?.first ?: 0) >= SAFE_MAJOR

actual object ExternalArchiver {
    private val found: String? by lazy { locate() }

    private val version: Pair<Int, Int>? by lazy {
        val tool = found ?: return@lazy null
        externalArchiverVersion(DesktopOs.runForOutput(listOf(tool), 10_000))
            .also { v ->
                if (v == null) AppLog.e("7-Zip: version not known ($tool)")
                else if (v.first < SAFE_MAJOR) AppLog.e("7-Zip ${v.first}.${v.second} is older than $SAFE_MAJOR.00: update it from 7-zip.org ($tool)")
            }
    }

    private fun locate(): String? {
        DesktopOs.getEnv("FETCHJET_7Z")?.takeIf { it.isNotBlank() }?.let { return it.takeIf { p -> DesktopOs.exists(p) } }
        val windows = DesktopOs.separator == '\\'
        val candidates = ArrayList<String>()
        if (windows) {
            for (root in listOf("ProgramFiles", "ProgramW6432", "ProgramFiles(x86)")) {
                DesktopOs.getEnv(root)?.let { candidates.add(it.trimEnd('\\') + "\\7-Zip\\7z.exe") }
            }
        } else {
            candidates.addAll(listOf("/opt/homebrew/bin/7zz", "/usr/local/bin/7zz", "/opt/homebrew/bin/7z", "/usr/local/bin/7z"))
        }
        val names = if (windows) listOf("7z.exe", "7za.exe", "7zz.exe") else listOf("7zz", "7z", "7za")
        val split = if (windows) ';' else ':'
        DesktopOs.getEnv("PATH").orEmpty().split(split).filter { it.isNotBlank() }.forEach { dir ->
            names.forEach { candidates.add(dir.trimEnd('/', '\\') + DesktopOs.separator + it) }
        }
        return candidates.firstOrNull { DesktopOs.exists(it) }
    }

    actual fun available(): Boolean = found != null && safeExternalArchiverVersion(version)

    internal fun tool(): String = found?.takeIf { available() }
        ?: throw ArchiveException("this kind of archive needs a verified 7-Zip version $SAFE_MAJOR.00 or newer")

    private fun utf8Console(): List<String> = version?.takeIf { it.first >= 21 }?.let { listOf("-sccUTF-8") } ?: emptyList()

    internal fun passwordSwitch(password: String?): List<String> =
        if (password.isNullOrEmpty()) listOf("-p$NO_PASSWORD") else emptyList()

    internal fun passwordInput(password: String?): ByteArray? {
        if (password.isNullOrEmpty()) return null
        val line = password.replace("\r", "").replace("\n", "") + "\n"
        return line.repeat(4).encodeToByteArray()
    }

    internal fun failure(text: String, password: String?, archive: String, exitCode: Int, last: String?): ArchiveException {
        val all = text.lowercase()
        return when {
            "wrong password" in all || "can not open encrypted archive" in all || "cannot open encrypted archive" in all ->
                ArchivePasswordException(wrong = password != null)

            "missing volume" in all || "unexpected end of archive" in all && ArchiveExtractor.isVolume(archive.lowercase()) ->
                ArchiveException(ArchiveExtractor.MISSING_PART)

            "can not open the file as archive" in all || "cannot open the file as archive" in all ->
                ArchiveException("this is not an archive 7-Zip can open")

            else -> ArchiveException(last?.removePrefix("ERROR: ")?.take(200) ?: "7-Zip could not extract it (code $exitCode)")
        }
    }

    internal suspend fun list(archive: String, password: String?): List<ExternalEntry> {
        val tool = tool()
        val command = listOf(tool, "l", "-slt", "-ba", "-bse1") + utf8Console() + passwordSwitch(password) + DesktopOs.nativePath(archive)
        val result = DesktopOs.runProcess(command, mergeStderr = true, stdinBytes = passwordInput(password) ?: ByteArray(0), timeoutMs = 120_000, maxOutputBytes = LIST_OUTPUT_LIMIT)
        if (result.outputOverflow) throw ArchiveException("the archive listing is larger than the limit")
        if (result.timedOut) throw ArchiveException("7-Zip took too long to read the archive")
        val entries = parseSlt(result.stdout)
        val usable = result.exitCode == 0 || (result.exitCode == 1 && entries.isNotEmpty())
        if (!usable || (entries.isEmpty() && "error" in result.stdout.lowercase())) {
            val last = result.stdout.lineSequence().map { it.trim() }.lastOrNull { it.startsWith("ERROR", true) || it.contains("error", true) }
            throw failure(result.stdout, password, archive, result.exitCode, last)
        }
        return entries
    }

    actual suspend fun streamEntry(
        archive: String, entry: ExternalEntry, password: String?, consume: suspend (Source) -> Unit
    ): Unit = withContext(Dispatchers.IO) {
        // Exact entry filter, no wildcard/case folding, no output-directory option.
        // stdout is the binary member; all diagnostics go to stderr.
        val command = listOf(tool(), "x", "-so", "-spd", "-ssc", "-bd", "-bsp0", "-bso0", "-bse2", "-y") +
            utf8Console() + passwordSwitch(password) + listOf("-i!" + entry.path, DesktopOs.nativePath(archive))
        val process = DesktopOs.startProcess(command, emptyMap(), null, pipeStdin = true,
            mergeStderr = false, captureOutput = true, detached = false)
        val finished = AtomicInt(0)
        try {
            coroutineScope {
                val guard = launch {
                    try { awaitCancellation() } finally { if (finished.value == 0) process.kill() }
                }
                val errors = async {
                    val diagnostic = Buffer()
                    val buffer = ByteArray(8192)
                    if (process.hasStderr) while (true) {
                        val n = process.readStderr(buffer)
                        if (n < 0) break
                        if (diagnostic.size + n > DIAGNOSTIC_LIMIT) {
                            process.kill()
                            throw ArchiveException("7-Zip diagnostics exceeded the limit")
                        }
                        diagnostic.write(buffer, 0, n)
                    }
                    diagnostic.readUtf8()
                }
                val writer = launch {
                    val input = passwordInput(password) ?: ByteArray(0)
                    try {
                        if (input.isNotEmpty()) process.writeStdin(input)
                    } finally {
                        input.fill(0)
                        process.closeStdin()
                    }
                }
                var ended = false
                val source = object : Source {
                    private val chunk = ByteArray(65536)
                    private var offset = 0
                    private var count = 0
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        require(byteCount >= 0L)
                        if (byteCount == 0L) return 0L
                        if (ended) return -1L
                        while (offset == count) {
                            count = process.readStdout(chunk)
                            offset = 0
                            if (count < 0) { ended = true; return -1L }
                        }
                        val n = minOf(byteCount, (count - offset).toLong()).toInt()
                        sink.write(chunk, offset, n)
                        offset += n
                        return n.toLong()
                    }
                    override fun close() = Unit // The process owner closes its pipes.
                    override fun timeout() = Timeout.NONE
                }
                var readFailure: Throwable? = null
                try {
                    consume(source)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (!ended) {
                        process.kill()
                        throw e
                    }
                    // At EOF prefer the tool's error, e.g. a wrong password, over
                    // the secondary shorter-than-declared error from the byte reader.
                    readFailure = e
                }
                if (!ended) throw ArchiveException("7-Zip output was not consumed completely")
                writer.join()
                process.waitFor(-1)
                val text = errors.await()
                val code = process.exitCode() ?: -1
                finished.value = 1
                guard.cancel()
                if (code != 0) throw failure(text, password, archive, code,
                    text.lineSequence().lastOrNull { it.startsWith("ERROR", true) || it.contains("error", true) })
                readFailure?.let { throw it }
            }
        } finally {
            process.kill()
            process.close()
        }
    }
}

internal fun parseSlt(output: String): List<ExternalEntry> {
    val entries = ArrayList<ExternalEntry>()
    var fields = HashMap<String, String>()
    fun flush() {
        val path = fields["Path"]
        if (path != null) {
            val attributes = fields["Attributes"].orEmpty()
            val unixMode = attributes.substringAfter(' ', "").trim()
            val winAttributes = attributes.substringBefore(' ')
            val isDirectory = fields["Folder"] == "+" || 'D' in winAttributes || unixMode.startsWith("d")
            val isLink = unixMode.startsWith("l") || 'L' in winAttributes ||
                listOf("Symbolic Link", "Hard Link", "Link").any { !fields[it].isNullOrBlank() }
            val size = fields["Size"]?.trim()?.toLongOrNull() ?: if (isDirectory) 0L else -1L
            val crc = fields["CRC"]?.trim()?.takeIf { it.isNotEmpty() }?.let {
                it.toLongOrNull(16)?.takeIf { value -> value in 0L..0xffffffffL }
                    ?: throw ArchiveException("invalid archive entry checksum")
            }
            val executable = unixMode.startsWith("-") && unixMode.any { it == 'x' || it == 's' || it == 't' }
            entries.add(ExternalEntry(path, size, isDirectory, isLink, crc, executable))
        }
        fields = HashMap()
    }
    for (raw in output.lineSequence()) {
        val line = raw.trimEnd('\r')
        if (line.isBlank()) {
            flush()
            continue
        }
        val cut = line.indexOf(" = ")
        if (cut > 0) {
            val key = line.substring(0, cut)
            if (key == "Path" && fields.containsKey("Path")) flush()
            fields[key] = line.substring(cut + 3)
        } else if (line.endsWith(" =")) {
            fields[line.dropLast(2)] = ""
        }
    }
    flush()
    return entries
}

internal actual suspend fun listWithExternalArchiver(archive: String, password: String?): List<ExternalEntry> =
    ExternalArchiver.list(archive, password)
