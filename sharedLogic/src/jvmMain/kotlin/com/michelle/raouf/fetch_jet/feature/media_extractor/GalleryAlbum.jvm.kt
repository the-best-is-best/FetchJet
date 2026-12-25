package com.michelle.raouf.fetch_jet.feature.media_extractor

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

internal actual suspend fun inspectExternalGalleryAlbum(source: GalleryAlbumSource): MediaPlaylist? =
    withContext(Dispatchers.IO) {
        val approval = galleryCliApproval(
            System.getenv("FETCHJET_GALLERY_DL_APPROVED"),
            System.getenv("FETCHJET_GALLERY_DL_PATH"),
            System.getenv("FETCHJET_GALLERY_DL_SHA256"),
        ) ?: return@withContext null
        verifiedGalleryAlbum(source, approval, ::galleryCliHashMatches) { command, timeout ->
            runInterruptible(Dispatchers.IO) { captureGalleryProcess(command, timeout) }
        }
    }

private fun captureGalleryProcess(command: List<String>, timeout: Long): GalleryToolOutput {
    val processBuilder = ProcessBuilder(command)
    for ((key, value) in galleryCliEnvironment) {
        if (value == null) processBuilder.environment().remove(key)
        else processBuilder.environment()[key] = value
    }
    val process = processBuilder.start()
    val overflow = AtomicBoolean(false)
    val stdout = ByteArrayOutputStream()
    val stderr = ByteArrayOutputStream()
    fun reader(input: InputStream, output: ByteArrayOutputStream): Thread = Thread {
        try {
            input.use {
                val buffer = ByteArray(8192)
                while (true) {
                    val count = it.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > GALLERY_CLI_OUTPUT_LIMIT) {
                        overflow.set(true)
                        process.destroyForcibly()
                        break
                    }
                    output.write(buffer, 0, count)
                }
            }
        } catch (_: Exception) {}
    }.also { it.isDaemon = true; it.start() }
    val out = reader(process.inputStream, stdout)
    val err = reader(process.errorStream, stderr)
    try {
        process.outputStream.close()
        val timedOut = !process.waitFor(timeout, TimeUnit.MILLISECONDS)
        if (timedOut) process.destroyForcibly()
        out.join(2000)
        err.join(2000)
        return GalleryToolOutput(stdout.toString(Charsets.UTF_8.name()), stderr.toString(Charsets.UTF_8.name()),
            if (process.isAlive) -1 else process.exitValue(), timedOut, overflow.get() || out.isAlive || err.isAlive)
    } finally {
        process.destroyForcibly()
        try { process.inputStream.close() } catch (_: Exception) {}
        try { process.errorStream.close() } catch (_: Exception) {}
    }
}
