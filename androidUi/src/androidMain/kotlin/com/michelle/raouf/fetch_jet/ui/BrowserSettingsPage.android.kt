package com.michelle.raouf.fetch_jet.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.AppLocalization
import com.michelle.raouf.fetch_jet.core.network.BrowserTabs
import com.michelle.raouf.fetch_jet.core.network.BrowserFilter
import com.michelle.raouf.fetch_jet.core.network.BrowserSettings
import com.michelle.raouf.fetch_jet.core.network.BrowserSettingsLabels

@Composable
internal fun BrowserSettingsEntry(
    strings: AppLocalization,
    tabs: BrowserTabs,
    enabled: Boolean,
    open: Boolean,
    onOpen: () -> Unit,
    showTrigger: Boolean = true,
    onClose: () -> Unit,
    liveUrl: () -> String,
    blocked: Int,
    bypass: Boolean,
    canBypass: Boolean,
    setBypass: (Boolean) -> Unit,
    onSaved: (BrowserSettings) -> Unit,
    permissions: @Composable () -> Unit,
    onCleared: () -> Unit
) {
    val labels = remember(strings.localeCode) { BrowserSettingsLabels(strings.localeCode) }
    if (showTrigger) IconButton(
        onClick = onOpen,
        enabled = enabled,
        modifier = Modifier.semantics { contentDescription = labels.title }
    ) {
        val tint = LocalContentColor.current
        Canvas(Modifier.size(24.dp)) {
            for (index in 0..2) {
                val y = (5 + 7 * index).dp.toPx()
                drawLine(tint, Offset(2.dp.toPx(), y), Offset(22.dp.toPx(), y), 2.dp.toPx())
                drawCircle(tint, 3.dp.toPx(), Offset(if (index == 1) 16.dp.toPx() else 8.dp.toPx(), y))
            }
        }
    }
    if (!open) return
    val lease = remember { tabs.generation }
    val site = remember { tabs.popupSite(liveUrl()) }
    var preferences by remember { mutableStateOf(tabs.settings) }
    var exception by remember { mutableStateOf(site?.let(tabs::popupException) == true) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BrowserSettingsPage(
            labels, strings.done, strings.cancel, strings.delete, preferences, site, exception, blocked,
            bypass, canBypass, setBypass,
            save = { value ->
                val saved = lease == tabs.generation && tabs.updateSettings(value)
                if (saved) {
                    preferences = value
                    if (!value.blockPopups) exception = false
                    onSaved(value)
                }
                saved
            },
            toggleException = { origin ->
                val saved = lease == tabs.generation && tabs.togglePopupException(origin, liveUrl())
                if (saved) exception = tabs.popupException(origin)
                saved
            },
            clear = {
                val cleared = lease == tabs.generation && tabs.clearTabs()
                if (cleared) {
                    onClose()
                    onCleared()
                }
                cleared
            },
            permissions = permissions,
            close = onClose
        )
    }
}

@Composable
private fun BrowserSettingsPage(
    labels: BrowserSettingsLabels,
    done: String,
    cancel: String,
    delete: String,
    settings: BrowserSettings,
    site: String?,
    exception: Boolean,
    blocked: Int,
    bypass: Boolean,
    canBypass: Boolean,
    setBypass: (Boolean) -> Unit,
    save: (BrowserSettings) -> Boolean,
    toggleException: (String) -> Boolean,
    clear: () -> Boolean,
    permissions: @Composable () -> Unit,
    close: () -> Unit
) {
    var confirm by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun change(value: BrowserSettings) { failed = !save(value) }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(labels.title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = close) { Text(done) }
            }
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                SettingsGroup {
                    BrowserChoice(labels.search, settings.engines, settings.engine, { it }) {
                        change(settings.copy(engine = it))
                    }
                    SettingDivider()
                    BrowserToggle(labels.home, settings.searchHome) { change(settings.copy(searchHome = it)) }
                    SettingDivider()
                    BrowserChoice(labels.zoom, settings.zoomLevels, settings.zoom, { "$it%" }) {
                        change(settings.copy(zoom = it))
                    }
                }
                SettingsGroup(labels.privacy) {
                    BrowserToggle(labels.popups, settings.blockPopups) { change(settings.copy(blockPopups = it)) }
                    if (settings.blockPopups && site != null) {
                        BrowserToggle(labels.exception, exception, "\u2066$site\u2069") {
                            failed = !toggleException(site)
                        }
                    }
                    SettingDivider()
                    BrowserToggle(labels.cookies, settings.thirdPartyCookies) { change(settings.copy(thirdPartyCookies = it)) }
                    SettingDivider()
                    val extraCount by com.michelle.raouf.fetch_jet.core.network.BrowserFilterListStore.domainCount.collectAsState()
                    val filterSummary = "\u2066" + BrowserFilter.domains.joinToString() + "\u2069" +
                        (if (extraCount > 0) " (+$extraCount)" else "")
                    BrowserToggle(labels.filter, settings.filterRequests, filterSummary) {
                        change(settings.copy(filterRequests = it))
                    }
                    if (settings.filterRequests || blocked > 0) {
                        SettingRow(labels.blocked) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(blocked.toString())
                                if (blocked > 0) {
                                    TextButton(onClick = { com.michelle.raouf.fetch_jet.core.network.BrowserBlockingStats.reset() }) {
                                        Text(delete)
                                    }
                                }
                            }
                        }
                    }
                    if (settings.filterRequests && canBypass) {
                        BrowserToggle(labels.bypass, bypass) { setBypass(it) }
                    }
                }
                permissions()
                SettingsGroup {
                    BrowserToggle(labels.attachments, settings.reviewAttachments) { change(settings.copy(reviewAttachments = it)) }
                    SettingDivider()
                    BrowserToggle(labels.restore, settings.restoreTabs, labels.privateUnavailable) { change(settings.copy(restoreTabs = it)) }
                    SettingDivider()
                    TextButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                        Text(labels.clearTabs, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(labels.clearTabs) },
        text = { Text(labels.kept) },
        confirmButton = { TextButton(onClick = { confirm = false; failed = !clear() }) { Text(delete) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(cancel) } }
    )
    if (failed) AlertDialog(
        onDismissRequest = { failed = false },
        text = { Text(labels.failure) },
        confirmButton = { TextButton(onClick = { failed = false }) { Text(done) } }
    )
}

@Composable
private fun BrowserToggle(label: String, checked: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) {
    Box(Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange)) {
        SettingRow(label, hint) { Switch(checked, onCheckedChange = null) }
    }
}

@Composable
private fun <T> BrowserChoice(label: String, values: List<T>, current: T, display: (T) -> String, pick: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SettingRow(label, display(current), onClick = { expanded = true }) { Text("▾") }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            values.forEach { value ->
                DropdownMenuItem(text = { Text(display(value)) }, onClick = { expanded = false; pick(value) })
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 840)
@Composable
private fun BrowserSettingsPreview() {
    MaterialTheme {
        BrowserSettingsPage(
            BrowserSettingsLabels("en"), "Done", "Cancel", "Delete",
            BrowserSettings(blockPopups = true), "https://example.invalid:443", false, 0,
            false, true, {},
            { true }, { true }, { true }, { PermissionPreview("en") }, {}
        )
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun BrowserRestorePrivacyPreview() {
    val labels = BrowserSettingsLabels("ar")
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme {
            Column {
                SettingsGroup(labels.privacy) {
                    BrowserToggle(labels.restore, false, labels.privateUnavailable) {}
                }
                PermissionPreview("ar")
            }
        }
    }
}

@Composable
private fun PermissionPreview(locale: String) {
    val labels = BrowserSettingsLabels(locale).permissions
    SettingsGroup(labels.title, labels.summary) {
        SettingRow("\u2066https://example.invalid:443\u2069")
        SettingRow(labels.camera, labels.allowed)
        SettingRow(labels.microphone, labels.request)
        SettingRow(labels.location, labels.unavailable)
        TextButton(onClick = {}) { Text(labels.revoke) }
    }
}
