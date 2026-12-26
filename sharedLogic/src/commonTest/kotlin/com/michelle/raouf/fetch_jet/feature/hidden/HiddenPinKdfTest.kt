package com.michelle.raouf.fetch_jet.feature.hidden

import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HiddenPinKdfTest {
    @Test fun commonPbkdf2MatchesIndependentHmacSha256Vectors() {
        val salt = "salt".encodeToByteArray()
        assertEquals("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
            commonPinKdf("password", salt, 1).toByteString().hex())
        assertEquals("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
            commonPinKdf("password", salt, 4096).toByteString().hex())
    }
    @Test fun platformPbkdf2AtProductionWorkFactorMatchesVector() {
        assertEquals("b6579bd51794353d1c7e3ddad2e44147ca2e049455c4813a62acc57c100565ec",
            pinKdf("123456", "00112233445566778899aabbccddeeff".decodeHex().toByteArray(), 600_000).toByteString().hex())
    }
    @Test fun hashComparisonRejectsDifferences() {
        assertTrue(constantTimeHashEquals("abcd", "abcd"))
        assertFalse(constantTimeHashEquals("abcd", "abce"))
        assertFalse(constantTimeHashEquals("abcd", "abc"))
    }
}
