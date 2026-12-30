package com.michelle.raouf.fetch_jet.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import com.michelle.raouf.fetch_jet.theme.FetchJetTheme

@Preview(showBackground = true, widthDp = 390)
@Composable
private fun WifiOnlySettingsLightPreview() {
    previewLocalization("en")
    FetchJetTheme(isDarkMode = false) {
        WifiOnlySettingsCard(enabled = false, onEnabledChange = {})
    }
}

@Preview(showBackground = true, widthDp = 390)
@Composable
private fun WifiOnlySettingsDarkPreview() {
    previewLocalization("en")
    FetchJetTheme(isDarkMode = true) {
        WifiOnlySettingsCard(enabled = true, onEnabledChange = {})
    }
}

@Preview(showBackground = true, widthDp = 390)
@Composable
private fun WifiOnlySettingsArabicRtlPreview() {
    previewLocalization("ar")
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        FetchJetTheme(isDarkMode = false) {
            WifiOnlySettingsCard(enabled = true, onEnabledChange = {})
        }
    }
}
