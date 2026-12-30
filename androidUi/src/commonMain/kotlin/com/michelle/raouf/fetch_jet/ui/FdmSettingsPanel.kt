package com.michelle.raouf.fetch_jet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.michelle.raouf.fetch_jet.core.edition.AppFeatures
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.network.NetworkSettings
import com.michelle.raouf.fetch_jet.core.update.UpdateManager
import com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository
import com.michelle.raouf.fetch_jet.getPlatform
import com.michelle.raouf.fetch_jet.theme.StatusCompleted
import com.michelle.raouf.fetch_jet.theme.StatusPaused
import com.michelle.raouf.fetch_jet.utils.formatSpeed
import com.tbib.kmp_localization.LocalizationManager

/** The pages of Settings, in the order of the side list. */
internal enum class SettingsSection(val glyph: String) {
    GENERAL("◐"),
    DOWNLOADS("↓"),
    SPEED("◷"),
    FILES("▤"),
    BROWSER("⧉"),
    DEVICES("⇄"),
    NETWORK("◎"),
    MEDIA("▶"),
    TORRENT("⇅"),
    REPORT("≡"),
    UPDATES("↻");

    val title: String
        get() = when (this) {
            GENERAL -> LocalizationManager.Strings.sectionGeneral
            DOWNLOADS -> LocalizationManager.Strings.sectionDownloads
            SPEED -> LocalizationManager.Strings.sectionSpeed
            FILES -> LocalizationManager.Strings.sectionFiles
            BROWSER -> LocalizationManager.Strings.sectionBrowser
            DEVICES -> LocalizationManager.Strings.sectionDevices
            NETWORK -> LocalizationManager.Strings.sectionNetwork
            MEDIA -> LocalizationManager.Strings.sectionMedia
            TORRENT -> LocalizationManager.Strings.sectionTorrent
            REPORT -> LocalizationManager.Strings.sectionReport
            UPDATES -> LocalizationManager.Strings.sectionUpdates
        }

    val blurb: String
        get() = when (this) {
            GENERAL -> LocalizationManager.Strings.sectionGeneralBlurb
            DOWNLOADS -> LocalizationManager.Strings.sectionDownloadsBlurb
            SPEED -> LocalizationManager.Strings.sectionSpeedBlurb
            FILES -> LocalizationManager.Strings.sectionFilesBlurb
            BROWSER -> LocalizationManager.Strings.sectionBrowserBlurb
            DEVICES -> LocalizationManager.Strings.sectionDevicesBlurb
            NETWORK -> LocalizationManager.Strings.sectionNetworkBlurb
            MEDIA -> LocalizationManager.Strings.sectionMediaBlurb
            TORRENT -> LocalizationManager.Strings.sectionTorrentBlurb
            REPORT -> LocalizationManager.Strings.sectionReportBlurb
            UPDATES -> LocalizationManager.Strings.sectionUpdatesBlurb
        }
}

/**
 * Settings: a list of pages on the left (each with a live one-line summary: "Dark · MB/s",
 * "3 at a time", "Setup needed"...) and the chosen page on the right. On narrow screens the
 * list is the first screen and a page opens over it with a back arrow.
 * Every change is saved and applied at once - there is no Save button to forget.
 */
@Composable
fun FdmSettingsPanel(
    destinationPath: String,
    disableTorrentUpload: Boolean,
    isDarkMode: Boolean,
    globalDownloadSpeedLimitBytes: Long,
    globalUploadSpeedLimitBytes: Long,
    speedDisplayUnit: String = "MB/s",
    speedPresetLowBytes: Long = 256L * 1024,
    speedPresetLowUnit: String = "KB/s",
    speedPresetMediumBytes: Long = 2L * 1024 * 1024,
    speedPresetMediumUnit: String = "MB/s",
    speedPresetFastBytes: Long = 3L * 1024 * 1024,
    speedPresetFastUnit: String = "MB/s",
    speedPresetHighBytes: Long = 20L * 1024 * 1024,
    speedPresetHighUnit: String = "MB/s",
    ytDlpStatus: String,
    isYtDlpInstalled: Boolean,
    isFfmpegInstalled: Boolean,
    jsRuntimeName: String = "",
    isJsRuntimeReady: Boolean = true,
    toolsDirectoryPath: String,
    torrentEngineStatus: String = "",
    isTorrentEngineReady: Boolean = true,
    isDownloadingYtDlp: Boolean,
    toolDownloadName: String? = null,
    toolDownloadFraction: Float? = null,
    monitorClipboard: Boolean = false,
    secureStorageWarning: Boolean = false,
    clipboardVideoPages: Boolean = false,
    sortIntoFolders: Boolean = false,
    extractArchives: Boolean = false,
    defaultConnections: Int = 0,
    pathResolver: PathResolver,
    onDestinationPathChanged: (String) -> Unit,
    onMonitorClipboardChanged: (Boolean) -> Unit = {},
    onClipboardVideoPagesChanged: (Boolean) -> Unit = {},
    onSortIntoFoldersChanged: (Boolean) -> Unit = {},
    onExtractArchivesChanged: (Boolean) -> Unit = {},
    onDefaultConnectionsChanged: (Int) -> Unit = {},
    pairedDevices: List<com.michelle.raouf.fetch_jet.feature.device_sync.PairedDevice> = emptyList(),
    onUnpairDevice: (String) -> Unit = {},
    themeMode: String = "system",
    onThemeModeChanged: (String) -> Unit = {},
    blockedDevices: List<com.michelle.raouf.fetch_jet.feature.device_sync.PairedDevice> = emptyList(),
    onUnblockDevice: (String) -> Unit = {},
    onDisableTorrentUploadToggled: (Boolean) -> Unit,
    onThemeToggled: () -> Unit,
    onLanguageChanged: (String) -> Unit = {},
    onGlobalDownloadSpeedLimitChanged: (Long) -> Unit,
    onGlobalUploadSpeedLimitChanged: (Long) -> Unit,
    onSpeedDisplayUnitChanged: (String) -> Unit = {},
    onSpeedPresetChanged: (com.michelle.raouf.fetch_jet.presentation.dashboard.SpeedPreset, Long, String) -> Unit = { _, _, _ -> },
    onDownloadYtDlpClicked: () -> Unit,
    onApplySettings: () -> Unit
) {
    val isJvm = getPlatform().isJvm
    val isIos = getPlatform().name.startsWith("iOS", ignoreCase = true)
    val updateState by UpdateManager.state.collectAsState()
    val maxAtOnce by QueueManagerRepository.getInstance().maxConcurrentDownloads.collectAsState()
    val visibleToDevices by com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
        .visibleToDevices.collectAsState()
    val netProxy by NetworkSettings.proxy.collectAsState()
    val netLogins by NetworkSettings.logins.collectAsState()
    val wifiOnlySupported = com.michelle.raouf.fetch_jet.core.network.platformDownloadNetworkMonitor().supported
    val wifiOnlyDownloads by com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
        .wifiOnlyDownloads.collectAsState()
    val groupByFolder by com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
        .groupByFolder.collectAsState()
    val videoPreference by com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
        .videoPreference.collectAsState()
    val scheduleOn by com.michelle.raouf.fetch_jet.core.power.SpeedSchedule.enabled.collectAsState()
    val scheduleCap by com.michelle.raouf.fetch_jet.core.power.SpeedSchedule.activeCap.collectAsState()
    val showMediaTools = isJvm || (isIos && AppFeatures.mediaExtractor)
    val sections = SettingsSection.entries.filter {
        when (it) {
            SettingsSection.MEDIA -> showMediaTools || !isIos
            SettingsSection.TORRENT -> AppFeatures.torrent
            SettingsSection.UPDATES -> updateState.supported
            SettingsSection.REPORT -> com.michelle.raouf.fetch_jet.feature.report.DownloadReport.ENABLED
            else -> true
        }
    }
    val unitKey = when (speedDisplayUnit) {
        "BYTES_PER_SEC", "BOTH" -> "MB/s"
        "BITS_PER_SEC" -> "Mbps"
        else -> speedDisplayUnit
    }
    val toolsReady = isYtDlpInstalled && isFfmpegInstalled

    // The live one-line summary under each page name.
    fun summary(s: SettingsSection): Pair<String, Color?> = when (s) {
        SettingsSection.GENERAL -> if (secureStorageWarning)
            LocalizationManager.Strings.secureStorageWarningTitle to com.michelle.raouf.fetch_jet.theme.StatusError
        else themeModeLabel(themeMode) + " · " + unitKey to null
        SettingsSection.DOWNLOADS -> folderName(destinationPath) + " · " +
                (if (maxAtOnce <= 0) LocalizationManager.Strings.summaryNoQueueLimit else LocalizationManager.Strings.summaryAtATime(
                    maxAtOnce
                )) to null

        SettingsSection.SPEED -> when {
            globalDownloadSpeedLimitBytes > 0 -> formatSpeed(globalDownloadSpeedLimitBytes, unitKey) to StatusPaused
            scheduleOn && scheduleCap != null -> LocalizationManager.Strings.speedScheduleActive to StatusCompleted
            scheduleOn -> LocalizationManager.Strings.speedScheduleTitle to null
            else -> LocalizationManager.Strings.summaryNoSpeedLimit to null
        }

        SettingsSection.FILES -> listOfNotNull(
            LocalizationManager.Strings.sortIntoFolders.takeIf { sortIntoFolders },
            LocalizationManager.Strings.groupByFolder.takeIf { groupByFolder },
            LocalizationManager.Strings.extractArchives.takeIf { extractArchives }
        ).joinToString(" · ").ifEmpty { LocalizationManager.Strings.organizeGroup + " · " + LocalizationManager.Strings.settingOff } to null

        SettingsSection.NETWORK -> networkSummary(netProxy, netLogins.size, wifiOnlySupported && wifiOnlyDownloads) to
                (if (netProxy.isOn) StatusCompleted else null)

        SettingsSection.MEDIA -> if (!showMediaTools) listOf(LocalizationManager.Strings.videoOriginal, "H.264 + AAC", "AV1 / VP9 + Opus")[videoPreference.ordinal] to null
        else if (toolsReady) LocalizationManager.Strings.settingsReady to StatusCompleted else LocalizationManager.Strings.summarySetupNeeded to StatusPaused
        SettingsSection.TORRENT -> (if (disableTorrentUpload) LocalizationManager.Strings.summaryUploadingOff else LocalizationManager.Strings.summaryUploadingOn) to null
        SettingsSection.BROWSER -> (when {
            isJvm -> "Edge · Firefox · Chrome"
            isIos -> "Safari"
            else -> "Firefox for Android"
        }) to null
        SettingsSection.DEVICES ->
            (if (visibleToDevices) LocalizationManager.Strings.summaryVisible else LocalizationManager.Strings.summaryHidden) +
                    (if (pairedDevices.isNotEmpty()) " · ${pairedDevices.size}" else "") to
                    (if (visibleToDevices) StatusCompleted else null)
        SettingsSection.REPORT -> LocalizationManager.Strings.sectionReportBlurb to null
        SettingsSection.UPDATES -> updateState.available?.let {
            LocalizationManager.Strings.summaryVersionAvailable(
                it.version
            ) to StatusCompleted
        }
            ?: (LocalizationManager.Strings.summaryVersion(updateState.currentVersion) to null)
    }

    var openSection by remember { mutableStateOf<SettingsSection?>(null) }
    val jump by SettingsJump.section.collectAsState()
    LaunchedEffect(jump) {
        jump?.let {
            if (it in sections) openSection = it
            SettingsJump.section.value = null
        }
    }

    @Composable
    fun page(s: SettingsSection) {
        if (secureStorageWarning) {
            Text(LocalizationManager.Strings.secureStorageWarningBody,
                color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp))
        }
        when (s) {
            SettingsSection.GENERAL -> GeneralPage(
                themeMode,
                unitKey,
                monitorClipboard,
                clipboardVideoPages,
                onThemeModeChanged,
                onLanguageChanged,
                onSpeedDisplayUnitChanged,
                onMonitorClipboardChanged,
                onClipboardVideoPagesChanged
            )

            SettingsSection.DOWNLOADS -> DownloadsPage(
                destinationPath,
                defaultConnections,
                pathResolver,
                onDestinationPathChanged,
                onDefaultConnectionsChanged
            )

            SettingsSection.SPEED -> SpeedPage(
                speedPresetLowBytes, speedPresetLowUnit,
                speedPresetMediumBytes, speedPresetMediumUnit,
                speedPresetFastBytes, speedPresetFastUnit,
                speedPresetHighBytes, speedPresetHighUnit,
                onSpeedPresetChanged
            )

            SettingsSection.FILES -> FilesPage(
                sortIntoFolders,
                extractArchives,
                onSortIntoFoldersChanged,
                onExtractArchivesChanged
            )

            SettingsSection.NETWORK -> NetworkPage(isIos)

            SettingsSection.MEDIA -> MediaToolsPage(
                ytDlpStatus, isYtDlpInstalled, isFfmpegInstalled, jsRuntimeName, isJsRuntimeReady,
                if (isIos) "" else toolsDirectoryPath, isDownloadingYtDlp, toolDownloadName, toolDownloadFraction,
                pathResolver, onDownloadYtDlpClicked, showTools = showMediaTools
            )

            SettingsSection.TORRENT -> TorrentPage(
                disableTorrentUpload, onDisableTorrentUploadToggled,
                globalUploadSpeedLimitBytes, onGlobalUploadSpeedLimitChanged,
                showEngine = isJvm, isTorrentEngineReady, torrentEngineStatus
            )

            SettingsSection.REPORT -> ReportPage()
            SettingsSection.UPDATES -> UpdatesSettingsCard()
            SettingsSection.BROWSER -> BrowserExtensionPage(isJvm)
            SettingsSection.DEVICES -> DevicesPage(pairedDevices, onUnpairDevice, blockedDevices, onUnblockDevice)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wide = maxWidth >= 720.dp
        if (wide) {
            val current = openSection?.takeIf { it in sections } ?: sections.first()
            Row(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .width(250.dp)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(end = 12.dp, top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    sections.forEach { s ->
                        val (hint, hintColor) = summary(s)
                        SectionNavItem(s, hint, hintColor, selected = s == current) {
                            openSection = s
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        LocalizationManager.Strings.changesSavedAutomatically,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                )
                val contentScroll = rememberScrollState()
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(contentScroll)
                            .padding(start = 28.dp, end = 14.dp, top = 4.dp, bottom = 28.dp)
                    ) {
                        Column(modifier = Modifier.widthIn(max = 720.dp)) {
                            PageHeader(current)
                            page(current)
                        }
                    }
                    AppScrollbar(contentScroll, Modifier.align(Alignment.CenterEnd))
                }
            }
        } else {
            val current = openSection?.takeIf { it in sections }
            if (current == null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    sections.forEach { s ->
                        val (hint, hintColor) = summary(s)
                        SectionNavItem(
                            s,
                            hint,
                            hintColor,
                            selected = false,
                            chevron = true
                        ) { openSection = s }
                    }
                    Text(
                        LocalizationManager.Strings.changesSavedAutomatically,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            } else {
                val sectionScroll = rememberScrollState()
                Box(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(sectionScroll)
                            .padding(start = 4.dp, end = 14.dp)
                            .padding(bottom = 24.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { openSection = null }
                                .padding(horizontal = 6.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("←", fontSize = 18.sp, color = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                LocalizationManager.Strings.settingsAllSettings,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        PageHeader(current)
                        page(current)
                    }
                    AppScrollbar(sectionScroll, Modifier.align(Alignment.CenterEnd))
                }
            }
        }
    }
}

@Composable
internal fun PageHeader(s: SettingsSection) {
    Text(s.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        s.blurb,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(modifier = Modifier.height(20.dp))
}

@Composable
internal fun SectionNavItem(
    s: SettingsSection,
    hint: String,
    hintColor: Color?,
    selected: Boolean,
    chevron: Boolean = false,
    onClick: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) accent.copy(alpha = 0.12f) else Color.Transparent)
            .clickable { onClick() }
            .heightIn(min = 56.dp)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(
                    if (selected) accent.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant.copy(
                        alpha = 0.5f
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                s.glyph,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                s.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (selected) accent else MaterialTheme.colorScheme.onSurface
            )
            Text(
                hint,
                fontSize = 12.sp,
                color = hintColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (chevron) {
            Text("›", fontSize = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---------------------------------------------------------------- pages
