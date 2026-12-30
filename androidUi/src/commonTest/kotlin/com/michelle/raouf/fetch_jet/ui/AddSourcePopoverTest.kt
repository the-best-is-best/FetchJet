package com.michelle.raouf.fetch_jet.ui

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.ArabicProvider
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.EnglishProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddSourcePopoverTest {
    @Test
    fun startsCollapsedAndOpensDismisses() {
        val initial = AddSourcePopoverState()
        assertFalse(initial.expanded)

        val opened = initial.open()
        assertTrue(opened.expanded)

        val dismissed = opened.dismiss()
        assertFalse(dismissed.expanded)
    }

    @Test
    fun selectingEitherOptionCollapsesAndEmitsOption() {
        val opened = AddSourcePopoverState(expanded = true)

        val (afterLink, linkOption) = opened.select(AddSourceOption.ADD_LINK)
        assertFalse(afterLink.expanded)
        assertEquals(AddSourceOption.ADD_LINK, linkOption)

        val (afterBrowser, browserOption) = opened.select(AddSourceOption.OPEN_BROWSER)
        assertFalse(afterBrowser.expanded)
        assertEquals(AddSourceOption.OPEN_BROWSER, browserOption)
    }

    @Test
    fun addDialogVisibilityDismissesPopoverOnlyWhenShown() {
        val opened = AddSourcePopoverState(expanded = true)
        assertTrue(opened.onAddDialogVisibleChanged(false).expanded)
        assertFalse(opened.onAddDialogVisibleChanged(true).expanded)
    }

    @Test
    fun englishAndArabicProvidersSupplyNonBlankLabels() {
        assertEquals("Add link", EnglishProvider.addSourceAddLink)
        assertEquals("Open browser", EnglishProvider.addSourceOpenBrowser)
        assertEquals("إضافة رابط", ArabicProvider.addSourceAddLink)
        assertEquals("فتح المتصفح", ArabicProvider.addSourceOpenBrowser)
        assertTrue(EnglishProvider.addSourceAddLink.isNotBlank())
        assertTrue(EnglishProvider.addSourceOpenBrowser.isNotBlank())
        assertTrue(ArabicProvider.addSourceAddLink.isNotBlank())
        assertTrue(ArabicProvider.addSourceOpenBrowser.isNotBlank())
    }
}
