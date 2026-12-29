package com.michelle.raouf.fetch_jet.presentation.dashboard

import kotlin.test.*

class PublicModelTest {
    private val hash = "ab".repeat(32)
    private fun model(entries: String, gated: String = "false", privateFlag: String = "false") =
        readModel("owner/name", 200, """{"id":"owner/name","sha":"0123456789012345678901234567890123456789","private":$privateFlag,"gated":$gated,"siblings":[$entries]}""".encodeToByteArray())

    @Test fun acceptsOnlyModelRootsAndExplicitIds() {
        assertEquals("owner/name",publicModelId("owner/name"))
        assertEquals("owner/name",publicModelId(" https://huggingface.co/owner/name/ "))
        assertEquals("owner/Model-1.5",publicModelId("owner/Model-1.5"))
        for (s in listOf("file.zip", "dir/file.bin", "example.org/archive", "https://example.org/a/b", "https://huggingface.co.evil/a/b",
            "https://user@huggingface.co/a/b", "http://huggingface.co/a/b", "https://huggingface.co/a/b?token=secret",
            "https://huggingface.co/a/b/resolve/main/a.bin", "https://huggingface.co/a/b/blob/main/file",
            "https://huggingface.co/spaces/demo", "https://huggingface.co/datasets/demo", "a/../b", "a/b.git", "a/b#x",
            "a/%2fb", "/a/b", "a/b\nc/d", "foo/bar baz", "a/b/c", "a/b/", "a/--b")) assertNull(publicModelId(s),s)
    }

    @Test fun metadataKeepsMissingValuesAndNeverPromotesBlobIds() {
        val result = model("""{"rfilename":"config.json","size":0,"blobId":"$hash"},{"rfilename":"x/y","lfs":{"sha256":"$hash","size":9000000000}},{"rfilename":"unknown"}""")
        assertEquals(listOf(ModelFile("config.json",0,null),ModelFile("x/y",9000000000,hash),ModelFile("unknown",null,null)),result.files)
    }

    @Test fun refusesRestrictedOrMisidentifiedResponses() {
        val entry = """{"rfilename":"x"}"""
        for (value in listOf("true","null","\"auto\"","\"manual\"","\"false\"")) {
            assertTrue(model(entry,gated=value).files.isEmpty())
            assertTrue(model(entry,privateFlag=value).files.isEmpty())
        }
        assertTrue(readModel("different/name",200,"""{"id":"owner/name","private":false,"gated":false,"siblings":[$entry]}""".encodeToByteArray()).files.isEmpty())
        for (code in listOf(301,302,307,401,403,404,429,500)) assertTrue(readModel("owner/name",code,byteArrayOf()).files.isEmpty())
    }

    @Test fun boundsAndValidatesUntrustedData() {
        assertTrue(readModel("owner/name",200,ByteArray(1048577)).files.isEmpty())
        assertTrue(model((0..2048).joinToString(",") { """{"rfilename":"$it"}""" }).files.isEmpty())
        for (s in listOf("""{"rfilename":"../x"}""","""{"rfilename":"x","size":-1}""","""{"rfilename":"x","lfs":{"sha256":"bad"}}""",
            """{"rfilename":"x"},{"rfilename":"x"}""","""{"rfilename":"/root"}""","bad")) assertTrue(model(s).files.isEmpty())
    }
}
