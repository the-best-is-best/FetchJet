package com.michelle.raouf.fetch_jet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.michelle.raouf.fetch_jet.theme.FetchJetTheme

@Composable
private fun AddSourcePopoverPreviewStage(isDarkMode: Boolean) {
    FetchJetTheme(isDarkMode = isDarkMode) {
        Surface {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                contentAlignment = Alignment.BottomEnd
            ) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AddSourcePopoverContent(
                        onAddLink = {},
                        onOpenBrowser = {},
                        modifier = Modifier.padding(end = 10.dp)
                    )
                    AddFab(onClick = {})
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun AddSourcePopoverLightPreview() {
    previewLocalization("en")
    AddSourcePopoverPreviewStage(isDarkMode = false)
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun AddSourcePopoverDarkPreview() {
    previewLocalization("en")
    AddSourcePopoverPreviewStage(isDarkMode = true)
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun AddSourcePopoverArabicRtlPreview() {
    previewLocalization("ar")
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        AddSourcePopoverPreviewStage(isDarkMode = false)
    }
}
