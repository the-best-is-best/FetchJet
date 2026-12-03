package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.deniscerri.ytdl.core.RuntimeManager
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.log.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

private fun Process.finishedWithin(timeoutMs: Long): Boolean {
    val started = System.nanoTime()
    while (true) {
        try {
            exitValue()
            return true
        } catch (_: IllegalThreadStateException) {
            if ((System.nanoTime() - started) / 1_000_000 >= timeoutMs) return false
            Thread.sleep(50)
        }
    }
}

actual suspend fun runLocalFfmpeg(args: List<String>, timeoutMs: Long): Boolean = withContext(Dispatchers.IO) {
    val ctx = PathResolver.appContext ?: return@withContext false
    try {
        RuntimeManager.init(ctx)
        val exe = RuntimeManager.ffmpegLocation.executable
        if (!exe.exists()) return@withContext false
        val p = RuntimeManager.launch(
            listOf(exe.absolutePath) + args,
            RuntimeManager.getEnvironment(),
            null,
            true
        )
        val out = StringBuilder()
        val t = Thread {
            try {
                p.inputStream.bufferedReader()
                    .forEachLine { if (out.length < 4000) out.appendLine(it) }
            } catch (_: Exception) {
            }
        }
        t.isDaemon = true; t.start()
        val finished = try {
            runInterruptible { p.finishedWithin(timeoutMs) }
        } catch (e: CancellationException) {
            p.destroy()
            Thread.interrupted()
            p.finishedWithin(3_000)
            throw e
        }
        if (!finished) {
            p.destroy(); return@withContext false
        }
        t.join(2000)
        if (p.exitValue() != 0) AppLog.e(
            "ffmpeg (local join) exit ${p.exitValue()}: ${
                out.toString().trim().takeLast(600)
            }"
        )
        p.exitValue() == 0
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AppLog.e("ffmpeg (local join) could not run: ${e.message}"); false
    }
}
