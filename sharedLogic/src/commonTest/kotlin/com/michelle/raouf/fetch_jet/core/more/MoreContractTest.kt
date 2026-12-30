package com.michelle.raouf.fetch_jet.core.more

import com.michelle.raouf.fetch_jet.core.update.AppRelease
import com.michelle.raouf.fetch_jet.core.update.UpdateState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MoreContractTest {
    private val sampleRelease = AppRelease(
        version = "2.5.0",
        tag = "v2.5.0",
        title = "FetchJet 2.5.0",
        notes = "Release notes",
        pageUrl = "https://example.invalid/release",
        publishedAt = "2026-12-30",
        assets = emptyList()
    )

    @Test
    fun mapsUpToDateCheckingAndUnsupportedStates() {
        val base = UpdateState(currentVersion = "2.4.0", supported = true).toMoreUpdateUiState()
        assertEquals("2.4.0", base.currentVersion)
        assertTrue(base.supported)
        assertFalse(base.checking)
        assertNull(base.availableVersion)
        assertFalse(base.isError)

        val checking = UpdateState(currentVersion = "2.4.0", supported = false, checking = true).toMoreUpdateUiState()
        assertFalse(checking.supported)
        assertTrue(checking.checking)
    }

    @Test
    fun mapsAvailableReleaseAndErrorFlags() {
        val available = UpdateState(available = sampleRelease, message = "Info").toMoreUpdateUiState()
        assertEquals("2.5.0", available.availableVersion)
        assertEquals("Info", available.message)
        assertFalse(available.isError)

        val netError = UpdateState(message = "Network error", messageIsError = true).toMoreUpdateUiState()
        assertTrue(netError.isError)

        val installError = UpdateState(message = "Install error", messageIsInstallError = true).toMoreUpdateUiState()
        assertTrue(installError.isError)
    }

    @Test
    fun defaultMoreUiStateUsesCanonicalLinks() {
        val state = MoreUiState(update = UpdateState().toMoreUpdateUiState())
        assertEquals(MoreLinks.SITE, state.siteUrl)
        assertEquals(MoreLinks.community, state.communityLinks)
    }
}
