package com.michelle.raouf.fetch_jet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.i18n.start.localizeStep
import com.michelle.raouf.fetch_jet.core.power.SpeedSchedule
import com.michelle.raouf.fetch_jet.core.power.SpeedWindow
import com.michelle.raouf.fetch_jet.core.startup.StartupLauncher
import com.michelle.raouf.fetch_jet.theme.StatusCompleted
import com.tbib.kmp_localization.LocalizationManager
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal fun GeneralPage(
    themeMode: String,
    unitKey: String,
    watchClipboard: Boolean,
    clipboardVideoPages: Boolean,
    onThemeModeChanged: (String) -> Unit,
    onLanguageChanged: (String) -> Unit,
    onSpeedDisplayUnitChanged: (String) -> Unit,
    onWatchClipboardChanged: (Boolean) -> Unit,
    onClipboardVideoPagesChanged: (Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        LanguageSettingsCard(onLanguageChanged)
        MainDownloaderSettingsCard()
        SettingsGroup(
            title = LocalizationManager.Strings.clipboardGroup,
            footer = LocalizationManager.Strings.clipboardFooter
        ) {
            SettingSwitch(
                title = LocalizationManager.Strings.watchClipboard,
                subtitle = if (watchClipboard) LocalizationManager.Strings.watchClipboardOn else LocalizationManager.Strings.settingOff,
                checked = watchClipboard,
                onChange = onWatchClipboardChanged
            )
            SettingDivider()
            SettingSwitch(
                title = LocalizationManager.Strings.alsoVideoPages,
                subtitle = LocalizationManager.Strings.alsoVideoPagesHint,
                checked = clipboardVideoPages,
                enabled = watchClipboard,
                onChange = onClipboardVideoPagesChanged
            )
        }
        val usage = com.michelle.raouf.fetch_jet.core.telemetry.UsageStatisticsSettings
        val enabled by usage.enabled.collectAsState()
        val usageSaveFailed by usage.saveFailed.collectAsState()
        SettingsGroup(title = LocalizationManager.Strings.moreStats) {
            SettingSwitch(title = LocalizationManager.Strings.usageStatisticsSend,
                subtitle = if (usageSaveFailed) LocalizationManager.Strings.usageStatisticsSaveFailed else LocalizationManager.Strings.usageStatisticsHint, checked = enabled,
                onChange = { usage.setEnabled(it) })
        }
        val diag = com.michelle.raouf.fetch_jet.core.log.DiagnosticsLog
        if (diag.canExport) {
            var savedTo by remember { mutableStateOf<String?>(null) }
            SettingsGroup(
                title = LocalizationManager.Strings.diagnosticsGroup,
                footer = savedTo?.let { LocalizationManager.Strings.logSavedTo(it) }
                    ?: LocalizationManager.Strings.diagnosticsFooter
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        LocalizationManager.Strings.saveLogToDownloads,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = {
                            savedTo = diag.export() ?: LocalizationManager.Strings.logCouldNotSave
                        },
                        shape = RoundedCornerShape(10.dp)
                    ) { Text(LocalizationManager.Strings.save) }
                }
            }
        }
        val linkBrowserMode by com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.linkOpenBrowserMode.collectAsState()
        SettingsGroup(title = LocalizationManager.Strings.browserTitle) {
            SettingRow(
                LocalizationManager.Strings.linkBrowserSetting,
                LocalizationManager.Strings.linkBrowserSettingHint
            ) {
                SegmentedPicker(
                    options = com.michelle.raouf.fetch_jet.core.settings.LinkOpenBrowserMode.entries,
                    selected = linkBrowserMode,
                    label = {
                        when (it) {
                            com.michelle.raouf.fetch_jet.core.settings.LinkOpenBrowserMode.ASK -> LocalizationManager.Strings.linkBrowserAsk
                            com.michelle.raouf.fetch_jet.core.settings.LinkOpenBrowserMode.SYSTEM -> LocalizationManager.Strings.linkBrowserDefault
                            com.michelle.raouf.fetch_jet.core.settings.LinkOpenBrowserMode.IN_APP -> LocalizationManager.Strings.linkBrowserInApp
                        }
                    },
                    onSelect = { com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.setLinkOpenBrowserMode(it) }
                )
            }
        }
        SettingsGroup(title = LocalizationManager.Strings.appearanceGroup) {
            SettingRow(
                LocalizationManager.Strings.themeTitle,
                LocalizationManager.Strings.themeHint
            ) {
                SegmentedPicker(
                    options = listOf("system", "light", "dark"),
                    selected = themeMode,
                    label = { themeModeLabel(it) },
                    onSelect = { if (it != themeMode) onThemeModeChanged(it) }
                )
            }
            SettingDivider()
            SettingRow(
                LocalizationManager.Strings.speedShownIn,
                LocalizationManager.Strings.speedShownInHint
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
            ) {
                SegmentedPicker(
                    options = listOf("MB/s", "KB/s", "Mbps", "Kbps"),
                    selected = unitKey,
                    label = { it },
                    onSelect = onSpeedDisplayUnitChanged
                )
            }
        }
        if (StartupLauncher.isSupported) StartupSettingsCard()
        WhenDoneSettingsCard()
    }
}

internal fun themeModeLabel(mode: String): String = when (mode) {
    "light" -> LocalizationManager.Strings.settingsThemeLight
    "dark" -> LocalizationManager.Strings.settingsThemeDark
    else -> LocalizationManager.Strings.settingsThemeSystem
}

/** Settings > Devices: whether others can find this device, and the devices paired with it. */
@Composable
internal fun DevicesPage(
    pairedDevices: List<com.michelle.raouf.fetch_jet.feature.device_sync.PairedDevice>,
    onUnpair: (String) -> Unit,
    blockedDevices: List<com.michelle.raouf.fetch_jet.feature.device_sync.PairedDevice> = emptyList(),
    onUnblock: (String) -> Unit = {}
) {
    val visible by com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
        .visibleToDevices.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        SettingsGroup(title = LocalizationManager.Strings.sysDeviceSendTitle) {
            SettingSwitch(
                title = LocalizationManager.Strings.visibleToDevices,
                subtitle = LocalizationManager.Strings.visibleToDevicesHint,
                checked = visible,
                onChange = { com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.setVisibleToDevices(it) }
            )
        }
        DeviceListGroup(
            title = LocalizationManager.Strings.pairedDevicesTitle,
            empty = LocalizationManager.Strings.noPairedDevices,
            devices = pairedDevices,
            action = LocalizationManager.Strings.unpairDevice,
            actionIsDanger = true,
            onAction = onUnpair
        )
        DeviceListGroup(
            title = LocalizationManager.Strings.blockedDevicesTitle,
            empty = LocalizationManager.Strings.noBlockedDevices,
            devices = blockedDevices,
            action = LocalizationManager.Strings.unblockDevice,
            actionIsDanger = false,
            onAction = onUnblock
        )
    }
}

/** A titled list of devices (name, platform) with one button per row. */
@Composable
private fun DeviceListGroup(
    title: String,
    empty: String,
    devices: List<com.michelle.raouf.fetch_jet.feature.device_sync.PairedDevice>,
    action: String,
    actionIsDanger: Boolean,
    onAction: (String) -> Unit
) {
    SettingsGroup(title = title) {
        if (devices.isEmpty()) {
            Text(
                empty,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp)
            )
        }
        devices.sortedBy { it.name.lowercase() }.forEachIndexed { i, device ->
            if (i > 0) SettingDivider()
            val host = device.name.substringBefore(" · ")
            val plat = device.name.substringAfter(" · ", "").ifBlank { device.platform }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        host,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                    if (plat.isNotBlank() && !plat.equals(host, ignoreCase = true)) {
                        Text(
                            plat,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
                OutlinedButton(
                    onClick = { onAction(device.id) },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        action,
                        color = if (actionIsDanger) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun DownloadsPage(
    destinationPath: String,
    defaultConnections: Int,
    pathResolver: PathResolver,
    onDestinationPathChanged: (String) -> Unit,
    onDefaultConnectionsChanged: (Int) -> Unit
) {
    val defaultDownloads = remember { pathResolver.getDownloadsDirectory() }
    var showDirectoryPicker by remember { mutableStateOf(false) }
    if (showDirectoryPicker) {
        DirectoryPickerDialog(
            initialPath = destinationPath,
            pathResolver = pathResolver,
            onDirectorySelected = { selected ->
                onDestinationPathChanged(selected)
                showDirectoryPicker = false
            },
            onDismissRequest = { showDirectoryPicker = false }
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        SettingsGroup(
            title = LocalizationManager.Strings.saveLocationGroup,
            footer = LocalizationManager.Strings.saveLocationFooter
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                FetchJetTextField(
                    value = destinationPath,
                    onValueChange = onDestinationPathChanged,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = LocalizationManager.Strings.settingsFolderPath,
                    leading = { Text("📁", fontSize = 15.sp) }
                )
                Spacer(modifier = Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { showDirectoryPicker = true },
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            LocalizationManager.Strings.settingsChooseFolder,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (pathResolver.isOpenFolderSupported()) {
                        OutlinedButton(
                            onClick = { pathResolver.openDirectoryInExplorer(destinationPath) },
                            shape = RoundedCornerShape(10.dp)
                        ) { Text(LocalizationManager.Strings.open) }
                    }
                    if (destinationPath != defaultDownloads) {
                        OutlinedButton(
                            onClick = { onDestinationPathChanged(defaultDownloads) },
                            shape = RoundedCornerShape(10.dp)
                        ) { Text(LocalizationManager.Strings.settingsUseDownloads) }
                    }
                }
            }
        }
        SettingsGroup(
            title = LocalizationManager.Strings.settingsConnectionsGroup,
            footer = LocalizationManager.Strings.connectionsFooter
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(
                    LocalizationManager.Strings.settingsConnectionsPerDownload,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    (listOf(0, 1, 4, 8, 16, 32)).forEach { n ->
                        val label =
                            if (n == 0) LocalizationManager.Strings.settingsConnectionsAuto else n.toString()
                        FilterChip(
                            selected = defaultConnections == n,
                            onClick = { onDefaultConnectionsChanged(n) },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }
        QueueSettingsCard()
    }
}

@Composable
internal fun SpeedPage(
    lowBytes: Long = 256L * 1024,
    lowUnit: String = "KB/s",
    mediumBytes: Long = 2L * 1024 * 1024,
    mediumUnit: String = "MB/s",
    fastBytes: Long = 3L * 1024 * 1024,
    fastUnit: String = "MB/s",
    highBytes: Long = 20L * 1024 * 1024,
    highUnit: String = "MB/s",
    onPresetChanged: (com.michelle.raouf.fetch_jet.presentation.dashboard.SpeedPreset, Long, String) -> Unit = { _, _, _ -> }
) {
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        SettingsGroup(
            title = LocalizationManager.Strings.speedPresetsTitle,
            footer = LocalizationManager.Strings.speedPresetsFooter
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = LocalizationManager.Strings.speedPresetHigh,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = LocalizationManager.Strings.speedLimitUnlimited,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            SettingDivider()
            Column(modifier = Modifier.padding(16.dp)) {
                SpeedPresetRow(
                    name = LocalizationManager.Strings.speedPresetFast,
                    bytes = fastBytes,
                    unit = fastUnit,
                    onChanged = { b, u ->
                        onPresetChanged(
                            com.michelle.raouf.fetch_jet.presentation.dashboard.SpeedPreset.FAST,
                            b, u
                        )
                    }
                )
            }
            SettingDivider()
            Column(modifier = Modifier.padding(16.dp)) {
                SpeedPresetRow(
                    name = LocalizationManager.Strings.speedPresetMedium,
                    bytes = mediumBytes,
                    unit = mediumUnit,
                    onChanged = { b, u ->
                        onPresetChanged(
                            com.michelle.raouf.fetch_jet.presentation.dashboard.SpeedPreset.MEDIUM,
                            b, u
                        )
                    }
                )
            }
            SettingDivider()
            Column(modifier = Modifier.padding(16.dp)) {
                SpeedPresetRow(
                    name = LocalizationManager.Strings.speedPresetLow,
                    bytes = lowBytes,
                    unit = lowUnit,
                    onChanged = { b, u ->
                        onPresetChanged(
                            com.michelle.raouf.fetch_jet.presentation.dashboard.SpeedPreset.LOW,
                            b, u
                        )
                    }
                )
            }
        }
        SpeedScheduleCard()
    }
}

@Composable
internal fun FilesPage(
    sortIntoFolders: Boolean,
    extractArchives: Boolean,
    onSortIntoFoldersChanged: (Boolean) -> Unit,
    onExtractArchivesChanged: (Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        SettingsGroup(
            title = LocalizationManager.Strings.organizeGroup
        ) {
            SettingSwitch(
                title = LocalizationManager.Strings.sortIntoFolders,
                subtitle = if (sortIntoFolders) LocalizationManager.Strings.sortIntoFoldersOn else LocalizationManager.Strings.sortIntoFoldersOff,
                checked = sortIntoFolders,
                onChange = onSortIntoFoldersChanged
            )
            Text(
                LocalizationManager.Strings.organizeFooter,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            )
            SettingDivider()
            val groupByFolder by com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.groupByFolder.collectAsState()
            SettingSwitch(
                title = LocalizationManager.Strings.groupByFolder,
                subtitle = if (groupByFolder) LocalizationManager.Strings.groupByFolderOn else LocalizationManager.Strings.groupByFolderOff,
                checked = groupByFolder,
                onChange = { com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.setGroupByFolder(it) }
            )
            SettingDivider()
            SettingSwitch(
                title = LocalizationManager.Strings.extractArchives,
                subtitle = if (extractArchives) LocalizationManager.Strings.extractArchivesOn else LocalizationManager.Strings.extractArchivesOff,
                checked = extractArchives,
                onChange = onExtractArchivesChanged
            )
        }
        SiteFoldersCard()
    }
}

/**
 * Time-of-day speed schedule (reads/writes [SpeedSchedule] directly). Each window has a start /
 * end time and a speed cap; outside every window the speed is unlimited.
 */
@Composable
private fun SpeedScheduleCard() {
    val enabled by SpeedSchedule.enabled.collectAsState()
    val windows by SpeedSchedule.windows.collectAsState()
    val activeCap by SpeedSchedule.activeCap.collectAsState()

    SettingsGroup(footer = LocalizationManager.Strings.speedScheduleFooter) {
        SettingSwitch(
            title = LocalizationManager.Strings.speedScheduleTitle,
            subtitle = if (enabled && activeCap != null)
                LocalizationManager.Strings.speedScheduleActive else null,
            checked = enabled,
            onChange = { SpeedSchedule.setEnabled(it) }
        )
        if (enabled) {
            if (windows.isEmpty()) {
                SettingDivider()
                Column(Modifier.padding(16.dp)) {
                    Text(
                        LocalizationManager.Strings.speedScheduleEmpty,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            windows.forEachIndexed { index, window ->
                SettingDivider()
                key(index) {
                    Column(Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Bottom
                        ) {
                            TimeField(
                                label = LocalizationManager.Strings.speedScheduleFrom,
                                minutes = window.startMinutes,
                                onChanged = {
                                    SpeedSchedule.updateWindow(
                                        index,
                                        window.copy(startMinutes = it)
                                    )
                                },
                                modifier = Modifier.weight(1f)
                            )
                            TimeField(
                                label = LocalizationManager.Strings.speedScheduleTo,
                                minutes = window.endMinutes,
                                onChanged = {
                                    SpeedSchedule.updateWindow(index, window.copy(endMinutes = it))
                                },
                                modifier = Modifier.weight(1f)
                            )
                            Box(Modifier.height(42.dp), contentAlignment = Alignment.Center) {
                                FieldIconButton(
                                    text = "✕",
                                    onClick = { SpeedSchedule.removeWindow(index) }
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        SpeedPresetRow(
                            name = "",
                            bytes = window.capBytes,
                            unit = window.capUnit,
                            onChanged = { b, u ->
                                SpeedSchedule.updateWindow(
                                    index,
                                    window.copy(capBytes = b, capUnit = u)
                                )
                            }
                        )
                    }
                }
            }
            SettingDivider()
            Column(Modifier.padding(16.dp)) {
                Button(
                    onClick = {
                        SpeedSchedule.addWindow(
                            SpeedWindow(
                                startMinutes = 8 * 60,
                                endMinutes = 18 * 60,
                                capBytes = 1L * 1024 * 1024,
                                capUnit = "MB/s"
                            )
                        )
                    },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        "+  " + LocalizationManager.Strings.speedScheduleAdd,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeField(
    label: String,
    minutes: Int,
    onChanged: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var text by remember { mutableStateOf(minutesToHm12(minutes)) }
    var isPm by remember { mutableStateOf((((minutes % 1440) + 1440) % 1440) >= 12 * 60) }
    FetchJetTextField(
        value = text,
        onValueChange = { raw ->
            val sanitized = raw.filter { it.isDigit() || it == ':' }.take(5)
            text = sanitized
            parseHm12(sanitized, isPm)?.let(onChanged)
        },
        modifier = modifier,
        label = label,
        placeholder = "8:00",
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        trailing = {
            AmPmToggle(isPm) { next ->
                isPm = next
                parseHm12(text, next)?.let(onChanged)
            }
        }
    )
}

@Composable
private fun AmPmToggle(isPm: Boolean, onToggle: (Boolean) -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(primary.copy(alpha = 0.14f))
            .clickable { onToggle(!isPm) }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            if (isPm) "PM" else "AM",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = primary,
            maxLines = 1
        )
    }
}

private fun minutesToHm12(m: Int): String {
    val mm = ((m % 1440) + 1440) % 1440
    val h24 = mm / 60
    val min = mm % 60
    val h12 = when (h24 % 12) {
        0 -> 12
        else -> h24 % 12
    }
    return "$h12:${min.toString().padStart(2, '0')}"
}

private fun parseHm12(text: String, isPm: Boolean): Int? {
    val parts = text.split(":")
    if (parts.size != 2) return null
    val h = parts[0].toIntOrNull() ?: return null
    val m = parts[1].toIntOrNull() ?: return null
    if (h !in 1..12 || m !in 0..59) return null
    val h24 = when {
        isPm && h == 12 -> 12
        isPm -> h + 12
        !isPm && h == 12 -> 0
        else -> h
    }
    return h24 * 60 + m
}

@Composable
internal fun TorrentPage(
    disableTorrentUpload: Boolean,
    onDisableTorrentUploadToggled: (Boolean) -> Unit,
    uploadLimit: Long,
    onUploadLimit: (Long) -> Unit,
    showEngine: Boolean,
    isTorrentEngineReady: Boolean,
    torrentEngineStatus: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        SettingsGroup {
            Column(modifier = Modifier.padding(16.dp)) {
                TrafficLimitSelector(
                    title = LocalizationManager.Strings.speedLimitUploadTorrents,
                    speedBytesPerSec = uploadLimit,
                    onSpeedChanged = onUploadLimit
                )
            }
        }
        SettingsGroup(title = LocalizationManager.Strings.torrentSharingGroup) {
            SettingSwitch(
                title = LocalizationManager.Strings.downloadOnlyNoUpload,
                subtitle = LocalizationManager.Strings.downloadOnlyNoUploadHint,
                checked = disableTorrentUpload,
                onChange = onDisableTorrentUploadToggled
            )
        }
        val torrentNetwork = com.michelle.raouf.fetch_jet.core.settings.TorrentConnectivitySettings
        val connectivity by torrentNetwork.preferences.collectAsState()
        SettingsGroup(title = LocalizationManager.Strings.torrentConnectivityGroup) {
            SettingSwitch(title = LocalizationManager.Strings.torrentPortMapping,
                subtitle = LocalizationManager.Strings.torrentPortMappingHint,
                checked = connectivity.portMapping, onChange = { torrentNetwork.setPortMapping(it) })
            SettingDivider()
            SettingSwitch(title = LocalizationManager.Strings.torrentDht,
                subtitle = LocalizationManager.Strings.torrentDhtHint,
                checked = connectivity.dht, onChange = { torrentNetwork.setDht(it) })
            SettingDivider()
            SettingSwitch(title = LocalizationManager.Strings.torrentLocalDiscovery,
                subtitle = LocalizationManager.Strings.torrentLocalDiscoveryHint,
                checked = connectivity.localDiscovery, onChange = { torrentNetwork.setLocalDiscovery(it) })
        }
        if (showEngine) {
            SettingsGroup(title = LocalizationManager.Strings.torrentEngineGroup) {
                SettingRow(
                    title = "libtorrent",
                    subtitle = localizeStep(torrentEngineStatus).ifBlank { null }
                ) {
                    if (isTorrentEngineReady) StatusLabel(
                        LocalizationManager.Strings.settingsReady,
                        StatusCompleted
                    )
                    else StatusLabel(
                        LocalizationManager.Strings.settingsNotReady,
                        MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- helpers

internal fun folderName(path: String): String =
    path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifBlank { path }

// ---------------------------------------------------------------- browser extension

/**
 * The browsers on this device and the extension in each one ([BrowserInstallRows]): Chromium
 * browsers load the copy bundled in the app, Firefox installs from Firefox Add-ons.
 */
@Composable
internal fun BrowserExtensionPage(isDesktop: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        SettingsGroup(
            title = LocalizationManager.Strings.extInstallGroup,
            footer = LocalizationManager.Strings.extensionInstallFooter
        ) {
            BrowserInstallRows()
            if (!isDesktop) {
                val bi = com.michelle.raouf.fetch_jet.core.browser.BrowserIntegration
                if (bi.canKeepReadyForBrowser) {
                    var keepReady by remember { mutableStateOf(bi.isKeptReadyForBrowser()) }
                    SettingDivider()
                    SettingSwitch(
                        title = LocalizationManager.Strings.keepReadyForBrowser,
                        subtitle = if (keepReady)
                            LocalizationManager.Strings.keepReadyOn
                        else
                            LocalizationManager.Strings.keepReadyOff,
                        checked = keepReady,
                        onChange = { keepReady = it; bi.setKeepReadyForBrowser(it) }
                    )
                }
                if (bi.canPopUpOverBrowser) {
                    var allowed by remember { mutableStateOf(bi.isPopUpAllowed()) }
                    LaunchedEffect(Unit) {
                        while (true) {
                            kotlinx.coroutines.delay(1500.milliseconds); allowed =
                                bi.isPopUpAllowed()
                        }
                    }
                    SettingDivider()
                    SettingSwitch(
                        title = LocalizationManager.Strings.popUpOverBrowser,
                        subtitle = if (allowed) LocalizationManager.Strings.popUpOverBrowserOn
                        else LocalizationManager.Strings.popUpOverBrowserOff,
                        checked = allowed,
                        onChange = { bi.requestPopUpPermission() }
                    )
                }
            }
        }
        BrowserConnectionsGroup()
    }
}

/**
 * Extensions the user allowed or blocked at the pairing dialog ([BridgePairing]). Shown so the
 * user can see what got in and revoke it, or let a blocked origin ask again. Hidden when empty.
 */
@Composable
private fun BrowserConnectionsGroup() {
    val pairing = com.michelle.raouf.fetch_jet.core.network.BridgePairing
    val allowed by pairing.legacyAllowed.collectAsState()
    val blocked by pairing.blocked.collectAsState()
    val paired by pairing.seenBrowsers.collectAsState()
    if (allowed.isEmpty() && blocked.isEmpty() && paired.isEmpty()) return
    SettingsGroup(
        title = LocalizationManager.Strings.extConnectionsGroup,
        footer = LocalizationManager.Strings.extConnectionsFooter
    ) {
        var first = true
        if (paired.isNotEmpty()) {
            first = false
            SettingRow(
                paired.keys.sorted().joinToString(", ") { it.replaceFirstChar { c -> c.uppercase() } },
                LocalizationManager.Strings.extPairedLabel
            ) {
                OutlinedButton(
                    onClick = { pairing.unpairAll() },
                    shape = RoundedCornerShape(10.dp)
                ) { Text(LocalizationManager.Strings.extUnpair) }
            }
        }
        allowed.sorted().forEach { origin ->
            if (!first) SettingDivider()
            first = false
            SettingRow(origin, LocalizationManager.Strings.extAllowedLabel) {
                OutlinedButton(
                    onClick = { pairing.revokeAllowed(origin) },
                    shape = RoundedCornerShape(10.dp)
                ) { Text(LocalizationManager.Strings.extRevoke) }
            }
        }
        blocked.sorted().forEach { origin ->
            if (!first) SettingDivider()
            first = false
            SettingRow(origin, LocalizationManager.Strings.extBlockedLabel) {
                OutlinedButton(
                    onClick = { pairing.unblock(origin) },
                    shape = RoundedCornerShape(10.dp)
                ) { Text(LocalizationManager.Strings.extUnblock) }
            }
        }
    }
}

@Composable
internal fun LanguagePickerContent(
    current: String,
    systemLabel: String,
    currentLanguageName: String,
    allLanguagesLabel: String,
    countryLabel: String,
    searchHint: String,
    backLabel: String,
    onSelect: (String) -> Unit
) {
    val catalog = com.michelle.raouf.fetch_jet.core.i18n.start.LanguageCatalog
    val systemCode = com.michelle.raouf.fetch_jet.core.i18n.start.AppLanguage.SYSTEM
    var showAll by remember { mutableStateOf(false) }
    var selectedCountry by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FetchJetTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = searchHint,
            modifier = Modifier.fillMaxWidth()
        )
        SegmentedPicker(
            options = listOf(false, true),
            selected = showAll,
            label = { if (it) allLanguagesLabel else countryLabel },
            onSelect = { showAll = it; selectedCountry = null }
        )
        SettingRow(
            title = if (current == systemCode) "$systemLabel ($currentLanguageName)" else systemLabel,
            onClick = { onSelect(systemCode) }
        ) {
            if (current == systemCode) Text("✓", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        }
        SettingDivider()
        if (showAll) {
            catalog.searchEnabledLocales(query).forEach { desc ->
                SettingRow(
                    title = desc.autonym,
                    subtitle = desc.englishName,
                    onClick = { onSelect(desc.code) }
                ) {
                    if (desc.code == current) Text("✓", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                }
            }
        } else if (selectedCountry != null) {
            val countryCode = selectedCountry!!
            val country = catalog.countries.firstOrNull { it.code == countryCode }
            SettingRow(title = "← $backLabel · ${country?.name ?: countryCode}", onClick = { selectedCountry = null })
            SettingDivider()
            catalog.enabledLanguagesForCountry(countryCode).forEach { desc ->
                SettingRow(
                    title = desc.autonym,
                    subtitle = desc.englishName,
                    onClick = { onSelect(desc.code) }
                ) {
                    if (desc.code == current) Text("✓", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                }
            }
        } else {
            catalog.searchCountries(query).forEach { country ->
                val langs = country.languageCodes.mapNotNull { catalog.descriptorFor(it)?.autonym }.joinToString(" · ")
                SettingRow(
                    title = country.name,
                    subtitle = langs,
                    onClick = {
                        if (country.languageCodes.size == 1) onSelect(country.languageCodes.first())
                        else selectedCountry = country.code
                    }
                ) { Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun LanguageSettingsCard(onLanguageChanged: (String) -> Unit) {
    val i18n = com.michelle.raouf.fetch_jet.core.i18n.start.AppLanguage
    val s = LocalizationManager.Strings
    var open by remember { mutableStateOf(false) }
    val current = i18n.choice
    val currentName = if (current == i18n.SYSTEM) "${s.systemLanguage} (${s.languageName})"
    else com.michelle.raouf.fetch_jet.core.i18n.start.appLanguages.firstOrNull { it.localeCode == current }?.languageName
        ?: current
    SettingsGroup(title = s.language) {
        SettingRow(s.language, s.languageHint, onClick = { open = true }) {
            androidx.compose.material3.TextButton(onClick = { open = true }) {
                Text("$currentName  ▾", fontWeight = FontWeight.SemiBold)
            }
        }
    }
    if (open) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(s.language) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    LanguagePickerContent(
                        current = current,
                        systemLabel = s.systemLanguage,
                        currentLanguageName = s.languageName,
                        allLanguagesLabel = s.homeFilterAllDownloads,
                        countryLabel = s.language,
                        searchHint = s.language,
                        backLabel = s.back,
                        onSelect = { code ->
                            open = false
                            if (code != current) onLanguageChanged(code)
                        }
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { open = false }) { Text(s.close) }
            }
        )
    }
}

@Composable
private fun SiteFoldersCard() {
    val rules by com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.siteFolders.collectAsState()
    var site by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    val resolver = remember { PathResolver() }
    val canAdd = com.michelle.raouf.fetch_jet.core.settings.SiteFolderRules.isValidSite(site) && folder.isNotBlank()
    SettingsGroup(
        title = LocalizationManager.Strings.siteFoldersGroup,
        footer = LocalizationManager.Strings.siteFoldersHint
    ) {
        if (rules.isEmpty()) SettingRow(title = LocalizationManager.Strings.siteFoldersEmpty)
        rules.forEach { rule ->
            SettingRow(title = rule.site, subtitle = rule.folder) {
                androidx.compose.material3.TextButton(
                    onClick = { com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.removeSiteFolder(rule.site) }
                ) {
                    Text(LocalizationManager.Strings.netRemove, color = MaterialTheme.colorScheme.error)
                }
            }
            SettingDivider()
        }
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FetchJetTextField(
                value = site,
                onValueChange = { site = it },
                label = LocalizationManager.Strings.siteFolderLink,
                placeholder = "example.com/course",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(LocalizationManager.Strings.siteFolderFolder, style = MaterialTheme.typography.labelMedium)
                    Text(
                        folder.ifBlank { LocalizationManager.Strings.siteFolderNotChosen },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (folder.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                    )
                }
                OutlinedButton(onClick = { picking = true }) { Text(LocalizationManager.Strings.siteFolderChoose) }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                Button(
                    enabled = canAdd,
                    onClick = {
                        if (com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.addSiteFolder(site, folder)) {
                            site = ""; folder = ""
                        }
                    }
                ) { Text(LocalizationManager.Strings.siteFolderAdd) }
            }
        }
    }
    if (picking) {
        DirectoryPickerDialog(
            initialPath = folder,
            pathResolver = resolver,
            onDirectorySelected = { folder = it; picking = false },
            onDismissRequest = { picking = false }
        )
    }
}

