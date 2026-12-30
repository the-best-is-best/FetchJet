package com.michelle.raouf.fetch_jet.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.ArabicProvider
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.EnglishProvider
import com.michelle.raouf.fetch_jet.feature.report.DayKey
import com.michelle.raouf.fetch_jet.feature.report.RangeReport
import com.michelle.raouf.fetch_jet.feature.report.ReportPeriod
import com.michelle.raouf.fetch_jet.feature.report.ReportUiState
import com.michelle.raouf.fetch_jet.feature.report.SiteShare
import com.michelle.raouf.fetch_jet.theme.FetchJetTheme
import com.tbib.kmp_localization.LocalizationManager

private fun sampleReportState() = ReportUiState(
    selectedPeriod = ReportPeriod.THIS_MONTH,
    rangeStart = DayKey(2026, 12, 1),
    rangeEnd = DayKey(2026, 12, 20),
    report = RangeReport(
        from = DayKey(2026, 12, 1),
        to = DayKey(2026, 12, 20),
        files = 14,
        bytes = 3_400_000_000L,
        siteCount = 3,
        sites = listOf(
            SiteShare("example.com", 7, 2_100_000_000L),
            SiteShare("cdn.example.net", 5, 950_000_000L),
            SiteShare("torrent", 2, 350_000_000L)
        )
    ),
    hasAnyTasks = true
)

internal fun previewLocalization(language: String) {
    LocalizationManager.registerProviders(EnglishProvider, ArabicProvider)
    LocalizationManager.setDefaultLanguage("en")
    LocalizationManager.changeLanguage(language)
}

@Preview(showBackground = true, widthDp = 390, heightDp = 760)
@Composable
private fun ReportPageLightPreview() {
    previewLocalization("en")
    FetchJetTheme(isDarkMode = false) {
        Box(modifier = Modifier.padding(16.dp)) {
            ReportScreenContent(state = sampleReportState(), onEvent = {})
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 640)
@Composable
private fun ReportPageDarkEmptyPreview() {
    previewLocalization("en")
    FetchJetTheme(isDarkMode = true) {
        Box(modifier = Modifier.padding(16.dp)) {
            ReportScreenContent(state = ReportUiState(hasAnyTasks = false), onEvent = {})
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 760)
@Composable
private fun ReportPageArabicRtlPreview() {
    previewLocalization("ar")
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        FetchJetTheme(isDarkMode = false) {
            Box(modifier = Modifier.padding(16.dp)) {
                ReportScreenContent(state = sampleReportState(), onEvent = {})
            }
        }
    }
}
