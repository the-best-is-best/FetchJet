package com.michelle.raouf.fetch_jet.feature.archive_extract

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExternalArchiverVersionTest {
    @Test fun refusesUnknownAndOutdatedVersions() {
        assertNull(externalArchiverVersion(null))
        assertNull(externalArchiverVersion("Unrecognized program"))
        assertFalse(safeExternalArchiverVersion(null))
        assertFalse(safeExternalArchiverVersion(externalArchiverVersion("7-Zip 24.09 (x64)")))
    }

    @Test fun acceptsSupportedVersions() {
        assertEquals(25 to 0, externalArchiverVersion("7-Zip 25.00 (x64)"))
        assertTrue(safeExternalArchiverVersion(externalArchiverVersion("7-Zip 25.00 (x64)")))
        assertEquals(26 to 2, externalArchiverVersion("7-Zip 26.02 (x64)"))
        assertTrue(safeExternalArchiverVersion(externalArchiverVersion("7-Zip 26.02 (x64)")))
    }
}