package com.michelle.raouf.fetch_jet.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.michelle.raouf.fetch_jet.theme.FetchJetTheme

@Preview(showBackground = true, widthDp = 390, heightDp = 640)
@Composable
private fun LanguagePickerLightPreview() {
    previewLocalization("en")
    FetchJetTheme(isDarkMode = false) {
        LanguagePickerContent(
            current = "en",
            systemLabel = "System",
            currentLanguageName = "English",
            allLanguagesLabel = "All",
            countryLabel = "Country",
            searchHint = "Search",
            backLabel = "Back",
            onSelect = {}
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 640)
@Composable
private fun LanguagePickerArabicRtlPreview() {
    previewLocalization("ar")
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        FetchJetTheme(isDarkMode = true) {
            LanguagePickerContent(
                current = "ar",
                systemLabel = "لغة النظام",
                currentLanguageName = "العربية",
                allLanguagesLabel = "الكل",
                countryLabel = "الدولة",
                searchHint = "بحث",
                backLabel = "رجوع",
                onSelect = {}
            )
        }
    }
}
