package com.michelle.raouf.fetch_jet.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BridgeAudioUrlTest {
    @Test fun absentAndHttpAudioRemainUsable() {
        assertEquals("", validatedBridgeAudioUrl(null))
        assertEquals("", validatedBridgeAudioUrl(""))
        assertEquals("https://example.invalid/track.m4a?token=fixture", validatedBridgeAudioUrl(" https://example.invalid/track.m4a?token=fixture "))
        assertEquals("http://127.0.0.1:8080/audio", validatedBridgeAudioUrl("http://127.0.0.1:8080/audio"))
    }

    @Test fun nonHttpMalformedAndOversizedAudioAreRefused() {
        listOf("file:///nonexistent-fixture", "ftp://example.invalid", "magnet:?xt=fixture",
            "https://", "https:///audio", "https://user:secret@example.invalid/a",
            "https://example.invalid/a\r\nb", "https://example.invalid/a b",
            "https://example.invalid/" + "x".repeat(8200)).forEach { assertNull(validatedBridgeAudioUrl(it)) }
    }
}
