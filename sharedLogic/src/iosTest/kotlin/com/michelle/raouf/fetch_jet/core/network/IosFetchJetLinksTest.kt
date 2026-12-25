package com.michelle.raouf.fetch_jet.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IosFetchJetLinksTest {
    @Test
    fun simpleDownloadIgnoresCookieButReviewedAddKeepsScopedHeader() {
        val prior = ExternalDownloadBridge.onExternalRequest
        val received = mutableListOf<ExternalDownloadRequest>()
        try {
            ExternalDownloadBridge.onExternalRequest = { received.add(it) }
            received.clear()
            val url = "https://cookie-boundary.invalid/file"
            assertTrue(IosFetchJetLinks.handle("fetchjet://download?url=https%3A%2F%2Fcookie-boundary.invalid%2Ffile&cookie=session%3Dfake"))
            val simple = received.single()
            assertEquals(url, simple.url)
            assertEquals("", simple.cookie)
            assertFalse(simple.direct)
            received.clear()
            val json = "%7B%22url%22%3A%22https%3A%2F%2Fcookie-boundary.invalid%2Ffile%22%2C%22cookie%22%3A%22session%3Dfake%22%2C%22direct%22%3Atrue%7D"
            assertTrue(IosFetchJetLinks.handle("fetchjet://add?json=$json"))
            val add = received.single()
            assertEquals(url, add.url)
            assertEquals("session=fake", add.toRequestHeaders()["Cookie"])
            assertFalse(add.direct)
            assertFalse(SiteCookieJar.headersFor(url, emptyMap()).containsKey("Cookie"))
        } finally {
            ExternalDownloadBridge.onExternalRequest = prior
        }
    }
}
