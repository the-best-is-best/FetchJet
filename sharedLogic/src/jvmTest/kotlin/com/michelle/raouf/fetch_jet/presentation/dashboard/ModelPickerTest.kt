package com.michelle.raouf.fetch_jet.presentation.dashboard

import kotlin.test.*

class ModelPickerTest {
    private val repo = "owner/model"
    private val sha = "a".repeat(40)
    private fun file(name: String, size: Long? = 5) = ModelFile(name, size, null)
    private fun pick(vararg files: ModelFile) = ModelPicker.create(repo, sha, files.toList())
    private fun ModelPicker.click(key: String) = change(scope, key)

    @Test fun shardsAreAtomicAndVariantsStaySeparate() {
        val a = "dir/test-Q4_K_M-00001-of-00002.gguf"
        val b = a.replace("00001","00002")
        val other = "dir/test-Q8_0.gguf"
        val p = pick(file(b,9), file(other), file(a,7), file("config.json"))!!
        assertEquals(3, p.choices.size)
        assertEquals(setOf("GGUF · Q4_K_M","GGUF · Q8_0","Config / tokenizer"), p.choices.map { it.group }.toSet())
        val s = p.click(a)
        assertEquals(listOf(a,b), s.selectedFiles.map { it.name })
        assertEquals(16L,s.plan?.totalBytes)
        assertNull(s.click(a).plan)
        assertEquals(21L,s.click("config.json").plan?.totalBytes)
        assertNull(p.click(b).plan)
    }

    @Test fun onlyOneSnapshotCanReachConfirmation() {
        val p = pick(file("config.json"),file("model.safetensors"))!!
        assertSame(p,p.change("$repo@${"b".repeat(40)}","config.json"))
        assertSame(p,p.change("different/repo@$sha","config.json"))
        assertSame(p,p.click(":review"))
        val s = p.click("config.json")
        assertFalse(s.click(":confirm").confirmed)
        val r = s.click(":review")
        assertSame(r,r.click("model.safetensors"))
        val done = r.click(":confirm")
        assertTrue(done.confirmed)
        assertEquals(sha,done.plan?.revision)
        assertEquals(repo,done.plan?.repository)
        assertEquals(1,done.plan?.files?.size)
        assertNull(done.click(":edit").click("config.json").plan)
    }

    @Test fun unsafeDestinationsAndBrokenSetsAreRejected() {
        for (n in listOf("a/../b","a//b","a/./b","/path","con.txt","file.","C:/test","foo\\x","%2fetc","x ".repeat(200),
            "name:stream","m-00002-of-00002.gguf","m-00-of-01.gguf","m-01-of-99.gguf","m-01-of-12345678910112.gguf")) {
            assertNull(pick(file(n)),n)
        }
        assertNull(pick(file("X"),file("x")))
        assertNull(pick(file("dir"),file("DIR/a.bin")))
        assertNull(pick(file("m-01-of-02.gguf"),file("m-02-of-03.gguf"),file("x")))
        assertNull(ModelPicker.create(repo,"main",listOf(file("x"))))
        assertNull(ModelPicker.create(repo,sha,List(2049) { file("$it") }))
    }

    @Test fun neverGuessUnknownOrOverflowingTotals() {
        val long = "a".repeat(190)+".safetensors"
        val p = pick(file(long,Long.MAX_VALUE),file("x",null),file("y",1))!!
        assertSame(p,p.click("x"))
        assertEquals(Long.MAX_VALUE,p.click(long).totalBytes)
        val overflow = p.click(long).click("y")
        assertNull(overflow.plan)
        assertFalse(overflow.click(":review").reviewing)
    }

    @Test fun invalidOrMissingRevisionNeverOffersAPlan() {
        for (rev in listOf("",",\"sha\":\"main\"",",\"sha\":null")) {
            val json = """{"id":"owner/model","private":false,"gated":false,"siblings":[{"rfilename":"x","size":1}]$rev}"""
            assertNull(readModel(repo,200,json.encodeToByteArray()).picker)
        }
    }
}
