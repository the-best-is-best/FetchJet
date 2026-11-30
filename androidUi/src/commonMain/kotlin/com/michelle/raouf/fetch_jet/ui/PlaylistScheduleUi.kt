package com.michelle.raouf.fetch_jet.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import com.michelle.raouf.fetch_jet.utils.formatBytes
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.util.currentEpochMs
import com.michelle.raouf.fetch_jet.core.util.formatLocalSchedule
import com.michelle.raouf.fetch_jet.core.util.localTimeOnDayEpochMs
import com.michelle.raouf.fetch_jet.core.util.localUtcOffsetMs
import com.michelle.raouf.fetch_jet.feature.media_extractor.MediaPlaylist
import com.michelle.raouf.fetch_jet.feature.media_extractor.allTicked
import com.michelle.raouf.fetch_jet.feature.media_extractor.anySelectable
import com.michelle.raouf.fetch_jet.feature.media_extractor.fileTag
import com.michelle.raouf.fetch_jet.feature.media_extractor.isFile
import com.michelle.raouf.fetch_jet.feature.media_extractor.shownName
import com.michelle.raouf.fetch_jet.presentation.dashboard.playlistCountLines
import com.michelle.raouf.fetch_jet.feature.media_extractor.PlaylistQuality
import com.tbib.kmp_localization.LocalizationManager

/** The videos of a playlist with checkboxes and one quality for all of them. */
@Composable
fun PlaylistSelectionCard(
    playlist: MediaPlaylist,
    quality: PlaylistQuality,
    onEntryToggled: (Int, Boolean) -> Unit,
    onSelectAll: (Boolean) -> Unit,
    onQualityChanged: (PlaylistQuality) -> Unit,
    onFolderChanged: (String) -> Unit,
    onUseSingleVideo: (() -> Unit)?,
    oldestFirst: Boolean = false,
    onOldestFirst: (Boolean) -> Unit = {},
    oldestFirstOffered: Boolean = false
) {
    val counts = playlistCountLines(playlist)
    val allSelected = playlist.allTicked
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(
                alpha = 0.35f
            )
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("📃", fontSize = 16.sp)
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = playlist.title,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = counts.count,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (counts.before.isNotEmpty()) Text(
                        text = counts.before,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (playlist.anySelectable) TextButton(onClick = { onSelectAll(!allSelected) }) {
                    Text(
                        if (allSelected) LocalizationManager.Strings.selectNone else LocalizationManager.Strings.selectAll,
                        fontSize = 12.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            FetchJetTextField(
                value = playlist.folderName ?: playlist.title,
                onValueChange = onFolderChanged,
                label = LocalizationManager.Strings.playlistFolder,
                leading = { Text("📁", fontSize = 14.sp) }
            )
            Text(
                text = LocalizationManager.Strings.playlistFolderHint,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )

            if (!playlist.fromBrowser) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    LocalizationManager.Strings.qualityForAllVideos,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PlaylistQuality.entries.forEach { q ->
                        ChoiceChip(
                            label = q.label,
                            selected = q == quality,
                            onClick = { onQualityChanged(q) })
                    }
                }
                Text(
                    text = LocalizationManager.Strings.qualityForAllVideosHint,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            if (oldestFirstOffered) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onOldestFirst(!oldestFirst) },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = oldestFirst, onCheckedChange = onOldestFirst)
                    Text(LocalizationManager.Strings.playlistOldestFirst, fontSize = 12.sp)
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth()
            ) {
                LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                    itemsIndexed(playlist.entries, key = { _, it -> it.index }) { position, entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !entry.locked) { onEntryToggled(entry.index, !entry.isSelected) }
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = entry.isSelected && !entry.locked,
                                enabled = !entry.locked,
                                onCheckedChange = { onEntryToggled(entry.index, it) })
                            if (!playlist.fromBrowser) Text(
                                text = "${position + 1}.",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(30.dp)
                            )
                            Column(modifier = Modifier.weight(1f).padding(vertical = 2.dp)) {
                                Text(
                                    text = entry.shownName(playlist.fromBrowser),
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (entry.locked) {
                                    Text(
                                        text = LocalizationManager.Strings.playlistInIt,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                } else if (entry.unavailable) {
                                    Text(
                                        text = LocalizationManager.Strings.playlistNotAvailable,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                } else if (entry.downloadedBefore) {
                                    Text(
                                        text = LocalizationManager.Strings.playlistDownloadedBefore,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (entry.isFile) {
                                val tagColor = Color(0xFF38BDF8)
                                Box(
                                    modifier = Modifier
                                        .padding(start = 6.dp, end = 4.dp)
                                        .background(tagColor.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                ) {
                                    Text(entry.fileTag(), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = tagColor)
                                }
                            }
                            if (!playlist.fromBrowser && !entry.unavailable && (entry.size > 0L || entry.size == -1L)) {
                                Text(
                                    text = if (entry.size > 0L) formatBytes(entry.size) else "…",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    modifier = Modifier.padding(start = 6.dp)
                                )
                            }
                            if (entry.durationSeconds > 0L) {
                                Text(
                                    text = clockText(entry.durationSeconds),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 6.dp, end = 4.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (onUseSingleVideo != null) {
                TextButton(onClick = onUseSingleVideo, modifier = Modifier.align(Alignment.End)) {
                    Text(LocalizationManager.Strings.downloadOnlyThisVideo, fontSize = 12.sp)
                }
            }
        }
    }
}

/**
 * When the download(s) start: now (default), in 30 min / 1 h, or at a time of day.
 * The chosen moment is shown in words ("tomorrow 02:00").
 */
@Composable
fun ScheduleStartSection(scheduleStartMs: Long, onScheduleChanged: (Long) -> Unit) {
    var showTimeFields by remember { mutableStateOf(false) }
    var hourText by remember { mutableStateOf("09") }
    var minuteText by remember { mutableStateOf("00") }
    var isPm by remember { mutableStateOf(false) }
    var dayOffset by remember { mutableStateOf(0) }
    var timeError by remember { mutableStateOf<String?>(null) }

    Text(
        LocalizationManager.Strings.whenToStart,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface
    )
    Spacer(modifier = Modifier.height(6.dp))
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ChoiceChip(
            LocalizationManager.Strings.scheduleNow,
            selected = scheduleStartMs == 0L && !showTimeFields
        ) {
            showTimeFields = false
            onScheduleChanged(0L)
        }
        ChoiceChip(LocalizationManager.Strings.scheduleIn30Min, selected = false) {
            showTimeFields = false
            onScheduleChanged(currentEpochMs() + 30 * 60_000L)
        }
        ChoiceChip(LocalizationManager.Strings.scheduleIn1Hour, selected = false) {
            showTimeFields = false
            onScheduleChanged(currentEpochMs() + 60 * 60_000L)
        }
        ChoiceChip(LocalizationManager.Strings.scheduleAtTime, selected = showTimeFields) {
            if (!showTimeFields) {
                // Start from the current local time; the user moves it forward from there.
                val minuteOfDay =
                    ((currentEpochMs() + localUtcOffsetMs()).mod(24L * 60 * 60 * 1000) / 60_000L).toInt()
                val h24 = minuteOfDay / 60
                hourText = (if (h24 % 12 == 0) 12 else h24 % 12).toString().padStart(2, '0')
                minuteText = (minuteOfDay % 60).toString().padStart(2, '0')
                isPm = h24 >= 12
                dayOffset = 0
                timeError = null
            }
            showTimeFields = true
        }
    }

    if (showTimeFields) {
        // 12-hour clock with AM / PM and a day: "01:49 PM, today" is what people mean;
        // a 24-hour "01:49" silently became 1:49 AM tomorrow.
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            LocalizationManager.Strings.scheduleDayLabel,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                0 to LocalizationManager.Strings.scheduleToday,
                1 to LocalizationManager.Strings.scheduleTomorrow,
                2 to LocalizationManager.Strings.scheduleIn2Days,
                3 to LocalizationManager.Strings.scheduleIn3Days,
                7 to LocalizationManager.Strings.scheduleInAWeek
            )
                .forEach { (d, label) ->
                    ChoiceChip(label, selected = dayOffset == d) {
                        dayOffset = d
                    }
                }
        }
        Spacer(modifier = Modifier.height(8.dp))
        val setTime: () -> Unit = {
            val h12 = hourText.toIntOrNull()?.coerceIn(1, 12) ?: 12
            val m = minuteText.toIntOrNull()?.coerceIn(0, 59) ?: 0
            hourText = h12.toString().padStart(2, '0')
            minuteText = m.toString().padStart(2, '0')
            val h24 = (h12 % 12) + if (isPm) 12 else 0
            val at = localTimeOnDayEpochMs(dayOffset, h24, m)
            if (at <= currentEpochMs()) {
                timeError =
                    LocalizationManager.Strings.scheduleTimePassed
            } else {
                timeError = null
                onScheduleChanged(at)
            }
        }
        Column(modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth()) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    TimeLabel(LocalizationManager.Strings.scheduleHourLabel, Modifier.weight(1f))
                    Spacer(modifier = Modifier.width(TIME_COLON_WIDTH))
                    TimeLabel(LocalizationManager.Strings.scheduleMinuteLabel, Modifier.weight(1f))
                    Spacer(modifier = Modifier.width(TIME_GAP + TIME_PERIOD_WIDTH))
                }
                Spacer(modifier = Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    TimeField(hourText, Modifier.weight(1f)) { hourText = it }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.width(TIME_COLON_WIDTH)
                    ) { Text(":", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
                    TimeField(minuteText, Modifier.weight(1f)) { minuteText = it }
                    Spacer(modifier = Modifier.width(TIME_GAP))
                    AmPmSwitch(isPm) { isPm = it }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = setTime,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().height(44.dp)
            ) { Text(LocalizationManager.Strings.scheduleSetTime, fontSize = 13.sp) }
        }
        timeError?.let {
            Text(
                text = it,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }

    if (scheduleStartMs > 0L) {
        Spacer(modifier = Modifier.height(6.dp))
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "🕑 ${
                    LocalizationManager.Strings.scheduleStartsAt(
                        formatLocalSchedule(
                            scheduleStartMs
                        )
                    )
                }",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }
    }
}

private val TIME_COLON_WIDTH = 20.dp
private val TIME_GAP = 12.dp
private val TIME_PERIOD_WIDTH = 108.dp

@Composable
private fun TimeLabel(text: String, modifier: Modifier) {
    Text(
        text,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

@Composable
private fun TimeField(value: String, modifier: Modifier, onValueChange: (String) -> Unit) {
    FetchJetTextField(
        value = value,
        onValueChange = { v -> onValueChange(v.filter { it.isDigit() }.take(2)) },
        centered = true,
        textStyle = MaterialTheme.typography.titleMedium,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier
    )
}

@Composable
private fun AmPmSwitch(isPm: Boolean, onChanged: (Boolean) -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier.width(TIME_PERIOD_WIDTH).height(FetchJetFieldHeight)
            .clip(shape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
    ) {
        listOf(
            false to LocalizationManager.Strings.scheduleAm,
            true to LocalizationManager.Strings.schedulePm
        ).forEach { (pm, label) ->
            val selected = pm == isPm
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.weight(1f).fillMaxHeight()
                    .background(if (selected) accent.copy(alpha = 0.18f) else Color.Transparent)
                    .selectable(selected = selected, role = Role.RadioButton) { onChanged(pm) }
            ) {
                Text(
                    label,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    color = if (selected) accent else MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
internal fun ChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surface.copy(
            alpha = 0.6f
        ),
        border = BorderStroke(
            1.dp,
            if (selected) accent else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
        ),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = if (selected) accent else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

/** Connections for a direct download: Auto (app setting) or a fixed count. */
@Composable
fun ConnectionsSection(selected: Int, appDefault: Int, onChanged: (Int) -> Unit) {
    Text(
        LocalizationManager.Strings.addConnectionsTitle,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface
    )
    Spacer(modifier = Modifier.height(6.dp))
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val autoLabel =
            if (appDefault > 0) LocalizationManager.Strings.connectionsAutoWithDefault(appDefault) else LocalizationManager.Strings.connectionsAuto
        ChoiceChip(autoLabel, selected = selected == 0) { onChanged(0) }
        listOf(1, 4, 8, 16, 32).forEach { n ->
            ChoiceChip(n.toString(), selected = selected == n) { onChanged(n) }
        }
    }
}
