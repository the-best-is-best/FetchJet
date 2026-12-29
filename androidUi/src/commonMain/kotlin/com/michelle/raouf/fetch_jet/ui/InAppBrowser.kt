package com.michelle.raouf.fetch_jet.ui

import androidx.compose.runtime.Composable

@Composable
internal expect fun InAppBrowser(startUrl: String, onClose: () -> Unit)
