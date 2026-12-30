package com.michelle.raouf.fetch_jet.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import com.michelle.raouf.fetch_jet.core.more.MoreUiState
import com.michelle.raouf.fetch_jet.core.more.MoreUpdateUiState
import com.michelle.raouf.fetch_jet.theme.FetchJetTheme

private fun sampleMoreState(
    availableVersion: String? = null,
    checking: Boolean = false,
    message: String? = null,
    isError: Boolean = false
) = MoreUiState(
    update = MoreUpdateUiState(
        currentVersion = "2.4.0",
        supported = true,
        checking = checking,
        availableVersion = availableVersion,
        message = message,
        isError = isError
    )
)

@Preview(showBackground = true, widthDp = 390, heightDp = 760)
@Composable
private fun MorePageLightPreview() {
    previewLocalization("en")
    FetchJetTheme(isDarkMode = false) {
        MoreScreenContent(state = sampleMoreState(), onEvent = {})
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 760)
@Composable
private fun MorePageDarkUpdatePreview() {
    previewLocalization("en")
    FetchJetTheme(isDarkMode = true) {
        MoreScreenContent(
            state = sampleMoreState(availableVersion = "2.5.0", message = "Check failed", isError = true),
            onEvent = {}
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 760)
@Composable
private fun MorePageArabicRtlPreview() {
    previewLocalization("ar")
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        FetchJetTheme(isDarkMode = false) {
            MoreScreenContent(state = sampleMoreState(), onEvent = {})
        }
    }
}
