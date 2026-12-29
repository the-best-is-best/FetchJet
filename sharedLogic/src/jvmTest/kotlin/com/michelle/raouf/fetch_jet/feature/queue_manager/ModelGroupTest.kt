package com.michelle.raouf.fetch_jet.feature.queue_manager

import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.presentation.dashboard.*
import kotlin.test.*

class ModelGroupTest {
    private val repo = "example/demo"
    private val rev = "b".repeat(40)
    private val first = ModelFile("small-01-of-02.bin", 300, null)
    private val second = ModelFile("small-02-of-02.bin", 200, null)
    private val extra = ModelFile("extra.json", 90, null)
    private val picker = requireNotNull(ModelPicker.create(repo, rev, listOf(extra, second, first)))

    @Test fun selectionAndGroupSurviveRealCache() {
        val selected = picker.change(picker.scope, first.name).change(picker.scope, ":review")
        val plan = assertNotNull(selected.plan)
        assertEquals(listOf(first, second), plan.files)
        assertEquals(500L, plan.totalBytes)
        val group = "hf-task_5_77"
        val tasks = plan.files.mapIndexed { i, file ->
            DownloadTask("task_$i", "https://huggingface.co/$repo/resolve/$rev/${file.name}", file.name,
                "/downloads/demo", EngineType.HTTP_DIRECT, status = DownloadStatus.PAUSED,
                playlistId = group, playlistTitle = "$repo · ${rev.take(12)}",
                modelRoot = "/downloads/demo", modelRelative = file.name, modelBytes = file.bytes!!)
        }
        val restored = TaskCache.decode(TaskCache.encode(tasks)).map { it.toTask("/fallback") }
        assertEquals(tasks.map { it.url }, restored.map { it.url })
        assertEquals(setOf(group), restored.map { it.playlistId }.toSet())
        assertEquals(tasks.map { it.playlistTitle }, restored.map { it.playlistTitle })
        assertEquals(listOf(first.name, second.name), restored.map { it.modelRelative })
        assertEquals(plan.totalBytes, restored.sumOf { it.modelBytes })
    }

    @Test fun staleAndMalformedGroupsCannotSelectFiles() {
        assertSame(picker, picker.change("$repo@${"a".repeat(40)}", first.name))
        assertSame(picker, picker.change(picker.scope, "../extra.json"))
        for (bad in listOf(extra, extra.copy(name = "EXTRA.json"), extra.copy(name = "../unsafe"),
            extra.copy(name = "extra.json/x"), first)) {
            assertNull(ModelPicker.create(repo, rev, listOf(extra, bad)))
        }
        assertNull(ModelPicker.create(repo, "main", listOf(extra)))
    }

    @Test fun everyLocaleHasPickerAndCompactFailureText() {
        val locales = "en ar de es fa fr hi id it ja ko pt ru tr zh".split(' ')
        val labels = locales.map { picker.labels(it) }
        assertEquals(15, labels.map { it.select }.distinct().size)
        for (text in labels) {
            assertTrue(text.save.length in 1..75)
            assertEquals(7, text.units.split(" ").size)
            assertTrue(text.size(466247L).startsWith("455.3 "))
            assertEquals(text.unknown, text.size(null))
            assertTrue(text.summary(picker.change(picker.scope, first.name)).contains("2 · 500 "))
            assertEquals(text.config, text.group("Config / tokenizer"))
            assertEquals(text.other, text.group("Other"))
            assertEquals("GGUF", text.group("GGUF"))
            for (status in listOf(302, 403, 404, 429, 500))
                assertTrue(readModel(repo, status, byteArrayOf()).message(text).isNotBlank())
        }
        assertEquals("455.3 Ko", picker.labels("fr-FR").size(466247L))
    }
}
