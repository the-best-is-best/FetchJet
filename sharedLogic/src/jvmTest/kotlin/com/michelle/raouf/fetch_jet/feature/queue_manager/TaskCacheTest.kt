package com.michelle.raouf.fetch_jet.feature.queue_manager

import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class TaskCacheTest {

    private val oldFormat =
        """[{"id":"task_1","url":"https://example.com/a \"b\".zip","fileName":"a.zip","destinationPath":"C:\\Users\\x\\Downloads","engineType":"HTTP_DIRECT","status":"ERROR","totalBytes":1048576,"downloadedBytes":512,"progress":0.5,"createdAtEpochMs":1793556675831,"formatId":"","originalUrl":"","clipStart":"","clipEnd":"","currentStepText":"","errorMessage":"HTTP 403: \"denied\"","disableUpload":false,"clipByCutting":false,"serverSupportsResume":"true","maxDownloadSpeedBytesPerSec":0,"maxUploadSpeedBytesPerSec":0,"hdrCookie":"a=1; b=2","hdrReferer":"https://example.com/","hdrUserAgent":"UA","torrentFiles":"","webSeeds":"","scheduledAtMs":0,"maxConnections":8},{"id":"task_2","url":"magnet:?xt=urn:btih:abc","fileName":"Sintel","destinationPath":"/sdcard/Download","engineType":"BITTORRENT","status":"DOWNLOADING","totalBytes":0,"downloadedBytes":0,"progress":0.0,"createdAtEpochMs":1,"formatId":"","originalUrl":"","clipStart":"","clipEnd":"","currentStepText":"","disableUpload":true,"clipByCutting":false,"serverSupportsResume":"","maxDownloadSpeedBytesPerSec":0,"maxUploadSpeedBytesPerSec":0,"hdrCookie":"","hdrReferer":"","hdrUserAgent":"","torrentFiles":"0:1:0;1:0:1","webSeeds":"https://a/ https://b/","scheduledAtMs":0,"maxConnections":0},{"id":"task_3","totalBytes":"not a number"},{"id":"task_4","url":"https://youtu.be/x","engineType":"MEDIA_STREAM","status":"QUEUED","formatId":"137+140","originalUrl":"https://www.youtube.com/watch?v=x","futureField":{"a":1}}]"""

    @Test
    fun encryptionFailureKeepsPriorRecordAndDoesNotBlockOtherTasks() {
        val task = TaskCache.decode(oldFormat).first().toTask("/default", DownloadStatus.PAUSED)
        val old = PersistedTask(id = task.id, url = "fjenc1:prior", hdrCookie = "fjenc1:cookie")
        val other = task.copy(id = "other", url = "other-url", requestHeaders = emptyMap(), progress = 0.7f)
        val saved = TaskCache.encode(listOf(task, other), previous = { mapOf(task.id to old) }) {
            if (it.startsWith("a=1")) throw com.michelle.raouf.fetch_jet.core.security.Secrets.ProtectionUnavailable()
            "fjenc1:fixture"
        }
        assertEquals(false, saved.contains("a=1"))
        val entries = TaskCache.decode(saved)
        assertEquals(old, entries.first())
        assertEquals(0.7f, entries.last().progress)
    }

    @Test
    fun encryptionFailureMustNotRewriteLegacyPlaintextFromPriorRecord() {
        val legacy = PersistedTask(id = "legacy", url = "fjenc1:prior",
            hdrCookie = "synthetic-legacy-cookie", hdrReferer = "https://example.invalid/private-referer",
            hdrExtra = "synthetic-legacy-extra", hdrSourceCookie = "synthetic-legacy-source-cookie")
        val task = legacy.toTask("/default", DownloadStatus.PAUSED)
        val other = task.copy(id = "other", url = "https://example.invalid/other",
            requestHeaders = emptyMap(), sourceCookie = null)
        val saved = TaskCache.encode(listOf(task, other), previous = { mapOf(task.id to legacy) }) {
            if (it == "synthetic-legacy-cookie") throw com.michelle.raouf.fetch_jet.core.security.Secrets.ProtectionUnavailable()
            "fjenc1:fixture"
        }
        assertEquals(false, saved.contains("synthetic-legacy-"))
        assertEquals(false, saved.contains("private-referer"))
        val records = TaskCache.decode(saved)
        assertEquals("fjenc1:prior", records.first().url)
        assertEquals(DownloadStatus.ERROR.name, records.first().status)
        assertEquals("other", records.last().id)
        assertEquals("fjenc1:fixture", records.last().url)
    }

    @Test
    fun newTaskWithUnavailableProtectionKeepsOtherTasksAndNeverSavesFailedField() {
        val task = TaskCache.decode(oldFormat).first().toTask("/default", DownloadStatus.PAUSED)
        val other = task.copy(id = "other", url = "https://example.invalid/other", requestHeaders = emptyMap())
        val saved = TaskCache.encode(listOf(task, other)) {
            if (it.startsWith("a=1")) throw com.michelle.raouf.fetch_jet.core.security.Secrets.ProtectionUnavailable()
            "fjenc1:fixture"
        }
        val records = TaskCache.decode(saved)
        assertEquals("", records.first().hdrCookie)
        assertEquals(false, saved.contains("a=1"))
        assertEquals(DownloadStatus.ERROR.name, records.first().status)
        assertEquals("Secure storage unavailable", records.first().errorMessage)
        assertEquals("other", records.last().id)
        assertEquals("fjenc1:fixture", records.last().url)
    }

    @Test
    fun mixedLegacyBackupDoesNotDuplicatePlaintext() {
        val clean = """[{"id":"one","url":"fjenc1:already","hdrCookie":"fjenc1:cookie"}]"""
        val raw = """[{"id":"one","url":"fjenc1:already","hdrCookie":"synthetic-cookie"}]"""
        val rawSubtitle = """[{"id":"one","url":"fjenc1:already","subtitles":"en\u0001English\u0001vtt\u00010\u00011\u0001https://example.invalid/private"}]"""
        assertEquals(clean, TaskCache.backupContent(raw, clean))
        assertEquals(clean, TaskCache.backupContent(rawSubtitle, clean))
        assertEquals(clean, TaskCache.backupContent("broken", clean))
        val unknown = """[{"id":"one","url":"fjenc1:already","hdrCookie":"fjenc1:cookie","legacyUnknown":"synthetic-unknown-secret"}]"""
        val blankId = """[{"id":"","url":"https://example.invalid/legacy"}]"""
        assertEquals(clean, TaskCache.backupContent(blankId, clean))
        val rewritten = TaskCache.backupContent(unknown, "replacement")
        assertEquals(TaskCache.decode(clean), TaskCache.decode(rewritten))
        assertEquals(false, rewritten.contains("synthetic-unknown-secret"))
        assertEquals(TaskCache.decode(clean), TaskCache.decode(TaskCache.backupContent(clean, "replacement")))
    }

    @Test
    fun resealedSameUrlPreservesLockedHeaderCiphertextButChangedUrlDoesNot() {
        val url = "https://example.invalid/fixture?token=synthetic"
        val protectedUrl = com.michelle.raouf.fetch_jet.core.security.Secrets.protect(url)
        val locked = PersistedTask(id = "fixture", url = protectedUrl,
            hdrCookie = "fjenc1:opaque-cookie", hdrReferer = "fjenc1:opaque-referer",
            hdrSourceCookie = "fjenc1:opaque-source-cookie", hdrExtra = "fjenc1:opaque-extra")
        val task = PersistedTask(id = locked.id, url = url).toTask("/default", DownloadStatus.PAUSED)
        val retained = mutableMapOf<String, PersistedTask>()
        val same = TaskCache.decode(TaskCache.encode(listOf(task), locked = mapOf(task.id to locked),
            onLockedHeadersRetained = { retained[it.id] = it }) { "fjenc1:new-ciphertext" }).single()
        assertEquals(setOf(task.id), retained.keys)
        retained.clear()
        assertEquals("fjenc1:opaque-cookie", same.hdrCookie)
        assertEquals("fjenc1:opaque-referer", same.hdrReferer)
        assertEquals("fjenc1:opaque-source-cookie", same.hdrSourceCookie)
        assertEquals("fjenc1:opaque-extra", same.hdrExtra)
        val changed = TaskCache.decode(TaskCache.encode(listOf(task.copy(url = "https://other.invalid/")),
            locked = mapOf(task.id to locked), onLockedHeadersRetained = { retained[it.id] = it }) {
            "fjenc1:new-ciphertext"
        }).single()
        assertEquals(emptySet(), retained.keys)
        assertEquals("", changed.hdrCookie)
        assertEquals("", changed.hdrReferer)
        assertEquals("", changed.hdrExtra)
        assertEquals("", changed.hdrSourceCookie)
        val withSource = locked.copy(sourceUrl = com.michelle.raouf.fetch_jet.core.security.Secrets.protect("https://old.invalid/post"))
        val changedSource = TaskCache.decode(TaskCache.encode(listOf(task.copy(sourceUrl = "https://new.invalid/post")),
            locked = mapOf(task.id to withSource), onLockedHeadersRetained = { retained[it.id] = it }) {
            "fjenc1:new-ciphertext"
        }).single()
        assertEquals("fjenc1:opaque-cookie", changedSource.hdrCookie)
        assertEquals("", changedSource.hdrSourceCookie)
        assertEquals("", retained[task.id]?.hdrSourceCookie)
        retained.clear()
        val replaced = TaskCache.decode(TaskCache.encode(listOf(task.copy(requestHeaders = mapOf("Cookie" to "replacement=fixture"))),
            locked = mapOf(task.id to locked), onLockedHeadersRetained = { retained[it.id] = it }) {
            "fjenc1:new-ciphertext"
        }).single()
        assertEquals("fjenc1:new-ciphertext", replaced.hdrCookie)
        assertEquals("", retained[task.id]?.hdrCookie)
        assertEquals("fjenc1:opaque-referer", retained[task.id]?.hdrReferer)
    }

    @Test
    fun legacySignedUrlsAndWebSeedsAreEncryptedLocallyAndRoundTrip() {
        val original = PersistedTask(id = "signed",
            url = "https://example.invalid/file?sig=synthetic-main",
            hdrReferer = "https://example.invalid/page?token=synthetic-ref",
            hdrCookie = "cookie=synthetic-cookie", hdrUserAgent = "Synthetic-UA",
            webSeeds = "https://a.example.invalid/file?token=synthetic-seed1 https://b.example.invalid/file?sig=synthetic-seed2")
        val task = original.toTask("/default")
        val saved = TaskCache.encode(listOf(task))
        for (marker in listOf("synthetic-main", "synthetic-ref", "synthetic-cookie", "synthetic-seed1", "synthetic-seed2")) {
            assertEquals(false, saved.contains(marker), "Local cache contains unprotected field")
        }
        val sealed = TaskCache.decode(saved).single()
        assertEquals(true, sealed.hdrReferer.startsWith("fjenc1:"))
        assertEquals("Synthetic-UA", sealed.hdrUserAgent)
        assertEquals(task, sealed.toTask("/default"))
    }

    @Test
    fun concurrentLocalCacheAndBackupSerializationSurviveEviction() {
        val executor = java.util.concurrent.Executors.newFixedThreadPool(4)
        val start = java.util.concurrent.CountDownLatch(1)
        try {
            val workers = (0..3).map { worker ->
                java.util.concurrent.Callable {
                    start.await()
                    repeat(520) { index ->
                        val marker = "local-fixture-$worker-$index"
                        val task = PersistedTask(id = marker, url = "https://example.invalid/$marker",
                            hdrCookie = "value=$marker").toTask("/default")
                        val encoded = TaskCache.encode(listOf(task))
                        assertFalse(encoded.contains("value=$marker"))
                        assertEquals(task, TaskCache.decode(encoded).single().toTask("/default"))
                        // Portable backup generation calls toPersisted directly.
                        assertEquals(task, task.toPersisted().toTask("/default"))
                    }
                }
            }.map(executor::submit)
            start.countDown()
            workers.forEach { it.get(120, java.util.concurrent.TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun explicitPauseSurvivesCacheAndOldEntriesRemainEligible() {
        val entry = TaskCache.decode(oldFormat).first()
        assertEquals(false, entry.manualPause)
        val task = entry.toTask("/default", DownloadStatus.PAUSED)
        val saved = TaskCache.decode(TaskCache.encode(listOf(task), setOf(task.id))).single()
        assertEquals(true, saved.manualPause)
        assertEquals("https://example.com/", saved.toTask("/default").requestHeaders["Referer"])
    }

    @Test
    fun readsTheFormatWrittenBy110() {
        var broken = 0
        val tasks = TaskCache.decode(oldFormat) { broken++ }.map { it.toTask("/default") }
        assertEquals(1, broken)
        assertEquals(listOf("task_1", "task_2", "task_4"), tasks.map { it.id })

        val failed = tasks[0]
        assertEquals("https://example.com/a \"b\".zip", failed.url)
        assertEquals("C:\\Users\\x\\Downloads", failed.destinationPath)
        assertEquals(DownloadStatus.ERROR, failed.status)
        assertEquals("HTTP 403: \"denied\"", failed.errorMessage)
        assertEquals(true, failed.serverSupportsResume)
        assertEquals("a=1; b=2", failed.requestHeaders["Cookie"])
        assertEquals(8, failed.maxConnections)
        assertEquals(0.5f, failed.progress)

        val torrent = tasks[1]
        assertEquals(EngineType.BITTORRENT, torrent.engineType)
        assertEquals(DownloadStatus.PAUSED, torrent.status)
        assertNull(torrent.serverSupportsResume)
        assertNull(torrent.errorMessage)
        assertEquals(listOf(true, false), torrent.torrentFiles.map { it.isSelected })
        assertEquals(1, torrent.torrentFiles[1].priority)
        assertEquals(listOf("https://a/", "https://b/"), torrent.webSeedUrls)

        val media = tasks[2]
        assertEquals("/default", media.destinationPath)
        assertEquals(DownloadStatus.QUEUED, media.status)
        assertEquals("137+140", media.formatId)
    }

    @Test
    fun writeThenReadKeepsEveryField() {
        val tasks = TaskCache.decode(oldFormat).map { it.toTask("/default") }
        val again = TaskCache.decode(TaskCache.encode(tasks)).map { it.toTask("/default") }
        assertEquals(tasks, again)
    }

    @Test
    fun readsARealCacheFile() {
        val path = System.getenv("FETCHJET_TASKS_FILE") ?: return
        val text = File(path).readText()
        var broken = 0
        val tasks = TaskCache.decode(text) { broken++ }
        assertEquals(0, broken)
        assertEquals(Regex("\"id\":").findAll(text).count(), tasks.size)
        val restored = tasks.map { it.toTask("/default") }
        assertEquals(
            restored,
            TaskCache.decode(TaskCache.encode(restored)).map { it.toTask("/default") })
        println("Real cache: ${tasks.size} tasks read")
    }
}
