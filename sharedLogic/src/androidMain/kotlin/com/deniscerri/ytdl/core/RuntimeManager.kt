/*
 * This file is derived from YTDLnis (https://github.com/deniscerri/ytdlnis),
 * Copyright (C) Denis Çerri and contributors, licensed under the GNU General Public License v3.0.
 * Modified for FetchJet (Copyright (C) 2026 Michelle Raouf). FetchJet as a whole is distributed
 * under the GNU General Public License v3.0 or later; see the LICENSE file in the repository root.
 */
package com.deniscerri.ytdl.core

import android.content.Context
import android.os.Build
import com.deniscerri.ytdl.core.RuntimeManager.execute
import com.deniscerri.ytdl.core.RuntimeManager.executeStreaming
import com.deniscerri.ytdl.core.models.ExecuteException
import com.deniscerri.ytdl.core.models.ExecuteResponse
import com.deniscerri.ytdl.core.models.YTDLRequest
import com.deniscerri.ytdl.core.packages.Deno
import com.deniscerri.ytdl.core.packages.FFmpeg
import com.deniscerri.ytdl.core.packages.NodeJS
import com.deniscerri.ytdl.core.packages.PackageBase
import com.deniscerri.ytdl.core.packages.Python
import com.deniscerri.ytdl.core.packages.QuickJS
import com.deniscerri.ytdl.core.stream.StreamGobbler
import com.deniscerri.ytdl.core.stream.StreamProcessExtractor
import com.deniscerri.ytdl.database.models.PackageItem
import com.deniscerri.ytdl.util.FileUtil
import com.michelle.raouf.fetch_jet.feature.media_extractor.ensureEjsCachePluginDir
import com.michelle.raouf.fetch_jet.feature.media_extractor.pruneEjsPlayerCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.Volatile
import kotlin.concurrent.read
import kotlin.coroutines.cancellation.CancellationException

object RuntimeManager {
    val idProcessMap = Collections.synchronizedMap(HashMap<String, Process>())
    lateinit var pythonLocation: PackageBase.PackageLocation
    lateinit var ffmpegLocation: PackageBase.PackageLocation
    lateinit var nodeLocation: PackageBase.PackageLocation
    lateinit var denoLocation: PackageBase.PackageLocation
    lateinit var quickJsLocation: PackageBase.PackageLocation
    var ytdlpPath: File? = null

    @Volatile
    var initialized = false
        private set

    private var initLatch = CountDownLatch(1)
    private val initLock = Any()

    private var updateLatch = CountDownLatch(1)
    private val updateLock = Any()
    private val mediaToolProcessLock = java.util.concurrent.locks.ReentrantReadWriteLock(true)

    const val BASENAME = "ytdlnis"
    const val ytdlpDirName = "yt-dlp"
    const val ytdlpBin = "yt-dlp"

    private var ENV_LD_LIBRARY_PATH: String? = null
    private var PATH: String? = null
    private var ENV_SSL_CERT_FILE: String? = null
    private var OPEN_SSL_CONF: String? = null
    private var ENV_PYTHONHOME: String? = null
    private var TMPDIR: String = ""
    private var PYTHON_SHIM_DIR: String = ""
    private var YTDLP_CACHE_DIR: String = ""
    private var EJS_CACHE_PLUGIN_DIR: String? = null

    private var NPM_CONFIG_PREFIX: String = ""
    private var NPM_CONFIG_CACHE: String = ""
    private var NPM_CLI_PATH: String = ""
    private var NODE_OPTIONS: String = ""
    private var NODE_HOME: String = ""

    val packages: List<PackageItem> = listOf(
        PackageItem("Python", Python),
        PackageItem("FFmpeg", FFmpeg),
        PackageItem("NodeJS", NodeJS),
        PackageItem("Deno", Deno)
    )

    fun init(appContext: Context) {
        if (initialized) return

        synchronized(initLock) {
            if (initialized) return

            runBlocking(Dispatchers.IO) {
                try {
                    val baseDir =
                        File(appContext.noBackupFilesDir, BASENAME).apply { if (!exists()) mkdir() }

                    val python = Python.getInstance()
                    val ffmpeg = FFmpeg.getInstance()
                    val nodeJS = NodeJS.getInstance()
                    val quickJS = QuickJS.getInstance()
                    val deno = Deno.getInstance()

                    coroutineScope {
                        val packages = listOf(python, ffmpeg, nodeJS, quickJS, deno)
                        packages.map { pkg ->
                            async {
                                pkg.init(appContext)
                            }
                        }.awaitAll()
                    }

                    //find location of libraries either from bundled or downloaded paths
                    pythonLocation = python.location
                    ffmpegLocation = ffmpeg.location
                    nodeLocation = nodeJS.location
                    denoLocation = deno.location
                    quickJsLocation = quickJS.location

                    val ytdlpDir = File(baseDir, ytdlpDirName)
                    ytdlpPath = File(ytdlpDir, ytdlpBin)
                    initYTDLP(appContext, ytdlpDir)

                    // node goes first: its libffi is newer than python's and both share the same file name,
                    // so with python first node fails to link and yt-dlp silently drops it as a js runtime
                    val locations = listOf(
                        nodeLocation,
                        pythonLocation,
                        ffmpegLocation,
                        quickJsLocation,
                        denoLocation,
                    )

                    val ldPaths = mutableListOf<String>()
                    locations.forEach {
                        val usrLib = File(it.ldDir, "usr/lib")
                        if (usrLib.exists()) {
                            ldPaths.add(usrLib.absolutePath)
                        } else if (it.ldDir.exists()) {
                            ldPaths.add(it.ldDir.absolutePath)
                        }
                    }
                    ldPaths.add(appContext.applicationInfo.nativeLibraryDir)
                    ENV_LD_LIBRARY_PATH = ldPaths.distinct().joinToString(":")

                    val binPaths =
                        locations.filter { it.binDir.exists() }.map { it.binDir.absolutePath }
                            .toMutableList()
                    binPaths.add(System.getenv("PATH") ?: "/system/bin")
                    PATH = binPaths.distinct().joinToString(":")

                    ENV_SSL_CERT_FILE = if (pythonLocation.isDownloaded) {
                        File(pythonLocation.ldDir.parentFile, "usr/etc/tls/cert.pem").absolutePath
                    } else {
                        pythonLocation.ldDir.absolutePath + "/usr/etc/tls/cert.pem"
                    }

                    OPEN_SSL_CONF = ""
                    if (nodeLocation.ldDir.exists()) {
                        OPEN_SSL_CONF =
                            File(nodeLocation.ldDir, "usr/etc/tls/openssl.cnf").absolutePath
                    }

                    ENV_PYTHONHOME = if (pythonLocation.isDownloaded) {
                        pythonLocation.ldDir.absolutePath + "/usr"
                    } else {
                        pythonLocation.ldDir.absolutePath + "/usr"
                    }
                    TMPDIR = appContext.cacheDir.absolutePath
                    YTDLP_CACHE_DIR = File(appContext.filesDir, "yt-dlp-cache").absolutePath
                    pruneEjsPlayerCache(YTDLP_CACHE_DIR)
                    EJS_CACHE_PLUGIN_DIR = ensureEjsCachePluginDir(
                        File(appContext.filesDir, "fetchjet-ejs-cache-plugin").absolutePath
                    )

                    NPM_CONFIG_PREFIX = File(appContext.filesDir, ".npm-global").absolutePath
                    NPM_CONFIG_CACHE = File(appContext.filesDir, ".npm-cache").absolutePath
                    // node and npm write config/cache into HOME, give them a dedicated writable dir
                    // the python HOME points into the package folder which gets wiped on package updates
                    NODE_HOME = File(appContext.filesDir, "node_home").absolutePath
                    listOf(
                        NODE_HOME,
                        NPM_CONFIG_PREFIX,
                        NPM_CONFIG_CACHE
                    ).forEach { File(it).mkdirs() }

                    if (nodeLocation.executable.exists()) {
                        NPM_CLI_PATH = File(
                            nodeLocation.ldDir,
                            "usr/lib/node_modules/npm/bin/npm-cli.js"
                        ).absolutePath

                        // android has no resolv.conf so node's default dns resolution fails
                        val optionsFile = File(appContext.filesDir, "node_dns_setup.js")
                        optionsFile.writeText(NodeJS.getDNSSetup())
                        NODE_OPTIONS = "--require ${optionsFile.absolutePath}"
                    }

                    PYTHON_SHIM_DIR = File(appContext.filesDir, "fj_python").absolutePath
                    copyAssetFolder(appContext, "fj_python", File(PYTHON_SHIM_DIR))
                    File(baseDir, "bin").mkdirs()
                    File(baseDir, "bin/ffprobe").let { if (!it.exists()) it.createNewFile() }

                    val ytdlpPluginsFolder = File(FileUtil.getBundledYTDLPPluginsPath(appContext))
                    copyAssetFolder(appContext, "yt_dlp_plugins", ytdlpPluginsFolder)

                    initialized = true
                } catch (e: Exception) {
                    e.printStackTrace()
                    initialized = false
                } finally {
                    initLatch.countDown()
                    updateLatch.countDown()
                }
            }
        }
    }

    fun copyAssetFolder(context: Context, assetFolderPath: String, targetFolder: File) {
        val assetManager = context.assets
        val files = assetManager.list(assetFolderPath) ?: return

        if (!targetFolder.exists()) {
            targetFolder.mkdirs()
        }

        for (file in files) {
            val assetPath = if (assetFolderPath.isEmpty()) file else "$assetFolderPath/$file"
            val subFiles = assetManager.list(assetPath)

            if (!subFiles.isNullOrEmpty()) {
                // It's a directory -> recursively copy it
                copyAssetFolder(context, assetPath, File(targetFolder, file))
            } else {
                // It's a file -> write to internal storage
                copyAssetFileIfNeeded(context, assetPath, File(targetFolder, file))
            }
        }
    }

    private fun copyAssetFileIfNeeded(context: Context, assetPath: String, outFile: File) {
        if (!outFile.exists()) {
            copyAssetFile(context, assetPath, outFile)
            return
        }

        // Compare hashes of asset vs local file
        val assetHash = context.assets.open(assetPath).use { calculateHash(it) }
        val fileHash = outFile.inputStream().use { calculateHash(it) }

        if (assetHash != fileHash) {
            copyAssetFile(context, assetPath, outFile)
        }
    }

    private fun calculateHash(inputStream: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        var bytesRead: Int
        while (inputStream.read(buffer).also { bytesRead = it } != -1) {
            digest.update(buffer, 0, bytesRead)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun copyAssetFile(context: Context, assetPath: String, outFile: File) {
        context.assets.open(assetPath).use { input ->
            FileOutputStream(outFile).use { output ->
                input.copyTo(output)
            }
        }
    }

    fun launch(
        command: List<String>,
        env: Map<String, String?>,
        directory: File?,
        mergeErr: Boolean
    ): Process {
        val exe = File(command[0])
        val args = command.drop(1)
        val target: NativeExec.Target? = when (exe.name) {
            "python" -> {
                val usr = File(pythonLocation.ldDir, "usr")
                val lib = File(usr, "lib")
                NativeExec.Target(
                    File(lib, "libpython3.14.so").absolutePath,
                    "Py_BytesMain",
                    listOf(lib, File(lib, "python3.14/site-packages/curl_cffi.libs"))
                        .joinToString(":") { it.absolutePath }
                )
            }
            "ffmpeg" -> NativeExec.Target("libffmpeg.so", "main", null)
            "ffprobe" -> NativeExec.Target("libffprobe.so", "main", null)
            "qjs" -> NativeExec.Target("libqjs.so", "main", null)
            else -> null
        }
        if (target == null) {
            val pb = ProcessBuilder(command).redirectErrorStream(mergeErr)
            pb.environment().putAll(env.filterValues { it != null }.mapValues { it.value!! })
            if (directory != null) pb.directory(directory)
            return pb.start()
        }
        val argv = listOf(exe.absolutePath) + args
        return NativeExec.start(target, argv, env, directory, mergeErr)
    }

    fun assertInit() {
        val success = initLatch.await(30, TimeUnit.SECONDS)
        if (!success || !initialized) {
            throw IllegalStateException("Instance not initialized")
        }
    }

    fun assertNoUpdate() {
        val completed = updateLatch.await(2, TimeUnit.MINUTES)
        if (!completed) {
            throw IllegalStateException("Update timed out or failed to complete")
        }
    }

    @Throws(ExecuteException::class)
    fun initYTDLP(appContext: Context, ytdlpDir: File) {
        if (!ytdlpDir.exists()) ytdlpDir.mkdirs()
        val ytdlpBinary = File(ytdlpDir, ytdlpBin)
        if (!YTDLUpdater.recoverPrevious(ytdlpDir)) throw ExecuteException("Unable to recover previous yt-dlp")
        if (!ytdlpBinary.exists()) {
            try {
                val resId =
                    appContext.resources.getIdentifier("ytdlp", "raw", appContext.packageName)
                val inputStream = if (resId != 0) {
                    appContext.resources.openRawResource(resId)
                } else {
                    appContext.assets.open("ytdlp")
                }
                inputStream.use { input ->
                    ytdlpBinary.parentFile?.mkdirs()
                    ytdlpBinary.outputStream().use { input.copyTo(it) }
                }
                ytdlpBinary.setExecutable(true, false)
            } catch (e: Exception) {
                ytdlpBinary.delete()
                throw ExecuteException("failed to initialize", e)
            }
        }
    }

    fun destroyProcessById(id: String): Boolean {
        if (idProcessMap.containsKey(id)) {
            val p = idProcessMap[id]
            var alive = true

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                alive = p!!.isAlive
            }
            if (alive) {
                // remove first so the executing thread treats the exit as a cancellation and not as a failure
                idProcessMap.remove(id)
                p?.let { destroyProcessTree(it) }
                return true
            }
        }
        return false
    }

    /**
     * Kills the process together with everything it spawned (ffmpeg, js runtimes used by yt-dlp etc.).
     * Process.destroy() alone only kills python and leaves its children running
     */
    private fun destroyProcessTree(process: Process) {
        val pid = process.pidOrNull()
        if (pid != null) {
            descendantPids(pid).forEach { child ->
                runCatching { android.os.Process.killProcess(child) }
            }
        }
        process.destroy()
    }

    private fun Process.pidOrNull(): Int? = runCatching {
        val field = javaClass.getDeclaredField("pid")
        field.isAccessible = true
        field.getInt(this)
    }.getOrNull() ?: runCatching {
        // android's process implementation prints itself as "Process[pid=123, hasExited=false]"
        Regex("""pid=(\d+)""").find(toString())?.groupValues?.get(1)?.toInt()
    }.getOrNull()

    private fun descendantPids(rootPid: Int): List<Int> {
        val childrenByParent = mutableMapOf<Int, MutableList<Int>>()
        File("/proc").listFiles()?.forEach { dir ->
            val pid = dir.name.toIntOrNull() ?: return@forEach
            // format is "pid (comm) state ppid ...", comm can contain spaces so read after the last ')'
            val stat = runCatching { File(dir, "stat").readText() }.getOrNull() ?: return@forEach
            val ppid = stat.substringAfterLast(')').trim().split(' ').getOrNull(1)?.toIntOrNull()
                ?: return@forEach
            childrenByParent.getOrPut(ppid) { mutableListOf() }.add(pid)
        }

        val result = mutableListOf<Int>()
        val queue = ArrayDeque(listOf(rootPid))
        while (queue.isNotEmpty()) {
            childrenByParent[queue.removeFirst()]?.forEach {
                result.add(it)
                queue.add(it)
            }
        }
        return result
    }

    /**
     * Process ids that got cancelled before their process was registered
     */
    private val cancelledProcessIds = Collections.synchronizedSet(HashSet<String>())

    private fun registerProcess(processId: String?, process: Process) {
        if (processId == null) return
        idProcessMap[processId] = process
        if (cancelledProcessIds.contains(processId)) {
            idProcessMap.remove(processId)
            destroyProcessTree(process)
            throw CanceledException()
        }
    }

    /**
     * Runs a blocking call (like [execute] or [executeStreaming]) so that cancelling the calling coroutine
     * also kills the process it started. The block has to pass the given processId to the execute call.
     * Without this, cancelling only stops the coroutine while yt-dlp keeps running in the background
     */
    suspend fun <T> runKillable(block: (processId: String) -> T): T {
        val processId = "killable_${UUID.randomUUID()}"
        return coroutineScope {
            val work = async(Dispatchers.IO) {
                try {
                    block(processId)
                } finally {
                    cancelledProcessIds.remove(processId)
                }
            }
            try {
                work.await()
            } catch (e: CancellationException) {
                if (!work.isCompleted) cancelledProcessIds.add(processId)
                destroyProcessById(processId)
                throw e
            }
        }
    }

    class CanceledException : Exception()

    private fun buildYTDLCommand(
        request: YTDLRequest,
        usingCacheDir: Boolean
    ): List<String> {
        assertInit()
        assertNoUpdate()

        if (ffmpegLocation.isAvailable) {
            request.addOption("--ffmpeg-location", ffmpegLocation.executable.absolutePath)
        }

        if (nodeLocation.isAvailable) {
            request.addOption("--js-runtimes", "node:${nodeLocation.executable.absolutePath}")
        }

        if (denoLocation.isAvailable) {
            request.addOption("--js-runtimes", "deno:${denoLocation.executable.absolutePath}")
        }

        if (quickJsLocation.isAvailable) {
            request.addOption("--js-runtimes", "quickjs:${quickJsLocation.executable.absolutePath}")
        }

        if (usingCacheDir && YTDLP_CACHE_DIR.isNotEmpty()) {
            request.addOption("--cache-dir", YTDLP_CACHE_DIR)
            EJS_CACHE_PLUGIN_DIR?.let { request.addOption("--plugin-dirs", it) }
        } else {
            request.addOption("--no-cache-dir")
        }

        com.michelle.raouf.fetch_jet.core.network.NetworkSettings.ytDlpArgs().chunked(2)
            .forEach { (k, v) -> request.addOption(k, v) }

        return mutableListOf(
            pythonLocation.executable.absolutePath,
            ytdlpPath!!.absolutePath
        ) + request.buildCommand()
    }

    fun execute(
        request: YTDLRequest,
        processId: String? = null,
        redirectErrorStream: Boolean = false,
        usingCacheDir: Boolean = true,
        callback: ((Float, Long, String) -> Unit)? = null
    ): ExecuteResponse {
        val fullCommand = buildYTDLCommand(request, usingCacheDir)
        return executeImpl(fullCommand, processId, redirectErrorStream, callback = callback)
    }

    fun executeImpl(
        fullCommand: List<String>,
        processId: String? = null,
        redirectErrorStream: Boolean = false,
        executeDirectory: File? = null,
        extraEnv: Map<String, String> = emptyMap(),
        callback: ((Float, Long, String) -> Unit)? = null
    ): ExecuteResponse = mediaToolProcessLock.read {

        if (processId != null && idProcessMap.containsKey(processId)) {
            throw ExecuteException("Process ID already exists")
        }

        val startTime = System.currentTimeMillis()
        val outBuffer = StringBuffer()
        val errBuffer = StringBuffer()

        val process = try {
            launch(fullCommand, getEnvironment() + extraEnv, executeDirectory, redirectErrorStream)
        } catch (e: IOException) {
            throw ExecuteException(e)
        }
        registerProcess(processId, process)

        try {
            val stdOutProcessor = StreamProcessExtractor(outBuffer, process.inputStream, callback)
            val stdErrProcessor = StreamGobbler(errBuffer, process.errorStream)

            stdOutProcessor.join()
            stdErrProcessor.join()

            val exitCode = process.waitFor()
            val out = outBuffer.toString()
            val err = errBuffer.toString()

            val successCodes = listOf(
                0, //Everything is successful
            )

            if (!successCodes.contains(exitCode)) {
                val safeError = com.michelle.raouf.fetch_jet.core.log.LogRedact.redact(err).takeLast(600)
                val safeOutput = com.michelle.raouf.fetch_jet.core.log.LogRedact.redact(out).takeLast(300)
                com.michelle.raouf.fetch_jet.core.log.AppLog.e("process exit $exitCode: $safeError $safeOutput")
                // Check if process was manually killed (removed from map)
                if (processId != null && !idProcessMap.containsKey(processId)) throw CanceledException()
                throw ExecuteException(err)
            }

            ExecuteResponse(fullCommand, exitCode, System.currentTimeMillis() - startTime, out, err)
        } catch (e: InterruptedException) {
            process.destroy()
            throw e
        } finally {
            if (processId != null) idProcessMap.remove(processId)
        }
    }

    private fun startProcess(
        fullCommand: List<String>,
        processId: String?,
        executeDirectory: File?
    ): Process {
        if (processId != null && idProcessMap.containsKey(processId)) {
            throw ExecuteException("Process ID already exists")
        }

        val process = try {
            launch(fullCommand, getEnvironment(), executeDirectory, false)
        } catch (e: IOException) {
            throw ExecuteException(e)
        }
        registerProcess(processId, process)
        return process
    }

    fun <T> executeStreaming(
        request: YTDLRequest,
        processId: String? = null,
        usingCacheDir: Boolean = true,
        outputHandler: (InputStream) -> T
    ): T {
        val fullCommand = buildYTDLCommand(request, usingCacheDir)
        return executeStreamingImpl(fullCommand, processId, outputHandler = outputHandler)
    }

    fun <T> executeStreamingImpl(
        fullCommand: List<String>,
        processId: String? = null,
        executeDirectory: File? = null,
        outputHandler: (InputStream) -> T
    ): T = mediaToolProcessLock.read {
        val process = startProcess(fullCommand, processId, executeDirectory = executeDirectory)
        val errBuffer = StringBuffer()

        try {
            val stdErrProcessor = StreamGobbler(errBuffer, process.errorStream)

            // Consume + fully drain stdout via the caller's handler BEFORE waitFor(),
            // to avoid deadlocking on a full stdout pipe while the process still runs.
            val result = process.inputStream.use { outputHandler(it) }

            stdErrProcessor.join()
            val exitCode = process.waitFor()
            val err = errBuffer.toString()

            if (exitCode != 0) {
                if (processId != null && !idProcessMap.containsKey(processId)) throw CanceledException()
                throw ExecuteException(err)
            }

            result
        } catch (e: InterruptedException) {
            process.destroy()
            throw e
        } finally {
            if (processId != null) idProcessMap.remove(processId)
        }
    }

    fun getEnvironment(): Map<String, String?> {
        val env = mutableMapOf<String, String?>()

        env["LD_LIBRARY_PATH"] = ENV_LD_LIBRARY_PATH
        if (OPEN_SSL_CONF != "") {
            env["OPENSSL_CONF"] = OPEN_SSL_CONF
        }
        env["SSL_CERT_FILE"] = ENV_SSL_CERT_FILE
        env["PATH"] = PATH
        env["PYTHONHOME"] = ENV_PYTHONHOME
        env["HOME"] = ENV_PYTHONHOME
        env["TMPDIR"] = TMPDIR
        env["NPM_CONFIG_PREFIX"] = NPM_CONFIG_PREFIX
        env["NPM_CONFIG_CACHE"] = NPM_CONFIG_CACHE
        env["NPM_CLI_PATH"] = NPM_CLI_PATH
        //env["NODE_OPTIONS"] = NODE_OPTIONS
        env["TERM"] = "xterm-256color"
        env["PYTHONPATH"] = PYTHON_SHIM_DIR
        env["PYTHONDONTWRITEBYTECODE"] = "1"

        return env
    }

    @Synchronized
    @Throws(ExecuteException::class)
    fun updateYTDL(
        appContext: Context,
        updateChannel: UpdateChannel = UpdateChannel.STABLE
    ): UpdateStatus? {
        assertInit()
        val lease = mediaToolProcessLock.writeLock()
        if (!lease.tryLock()) return null

        synchronized(updateLock) {
            if (updateLatch.count >= 0) {
                updateLatch = CountDownLatch(1)
            }
        }

        return try {
            YTDLUpdater.update(appContext, updateChannel)
        } catch (e: IOException) {
            throw ExecuteException("failed to update youtube-dl", e)
        } finally {
            synchronized(updateLock) {
                updateLatch.countDown()
            }
            lease.unlock()
        }
    }

    fun version(appContext: Context?): String? {
        return YTDLUpdater.version(appContext)
    }

    fun versionName(appContext: Context?): String? {
        return YTDLUpdater.versionName(appContext)
    }

    enum class UpdateStatus {
        DONE, ALREADY_UP_TO_DATE
    }

    open class UpdateChannel(val apiUrl: String) {
        object STABLE : UpdateChannel("https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest")
    }

    @JvmStatic
    fun getInstance() = this
}
