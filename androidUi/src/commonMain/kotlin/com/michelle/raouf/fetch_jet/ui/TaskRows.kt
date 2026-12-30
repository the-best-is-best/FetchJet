package com.michelle.raouf.fetch_jet.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.i18n.start.localizeStep
import com.michelle.raouf.fetch_jet.core.util.currentEpochMs
import com.michelle.raouf.fetch_jet.core.util.formatLocalSchedule
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.RetainedSectionState
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.canResume
import com.michelle.raouf.fetch_jet.domain.model.etaSeconds
import com.michelle.raouf.fetch_jet.domain.model.STEP_PREPARING_FILE
import com.michelle.raouf.fetch_jet.domain.model.isPreparingFile
import com.michelle.raouf.fetch_jet.utils.decodeUnicodeText
import com.michelle.raouf.fetch_jet.utils.formatBytes
import com.michelle.raouf.fetch_jet.utils.formatSpeed
import com.michelle.raouf.fetch_jet.utils.formatTaskRowSize
import com.tbib.kmp_localization.LocalizationManager

/**
 * Compact list rows (the redesign): a download is one line - kind, name, state, progress,
 * speed, time left and one quick action. Everything else (all details and every action) is in
 * the details view the row opens.
 */

private val AudioExt = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus")

/** Short type tag shown in the row's square: VID, AUD, MAG, ZIP, ISO... */
fun taskKindTag(task: DownloadTask): String {
    val ext = task.fileName.substringAfterLast('.', "").lowercase()
    return when {
        task.engineType == EngineType.BITTORRENT -> "MAG"
        task.engineType == EngineType.MEDIA_STREAM -> if (ext in AudioExt) "AUD" else "VID"
        ext in AudioExt -> "AUD"
        ext in setOf("mp4", "mkv", "webm", "mov", "avi") -> "VID"
        ext.length in 2..4 && ext.all { it.isLetterOrDigit() } -> ext.uppercase()
        else -> "FILE"
    }
}

private fun kindColor(tag: String): Color = when (tag) {
    "VID" -> Color(0xFFC4B5FD)
    "AUD" -> Color(0xFF6EE7B7)
    "MAG" -> Color(0xFFF9A8D4)
    "ZIP", "RAR", "7Z" -> Color(0xFFFCD34D)
    "ISO", "IMG", "DMG" -> Color(0xFF93C5FD)
    "EXE", "MSI", "APK" -> Color(0xFFFDBA74)
    else -> Color(0xFFB7C0D8)
}

private fun etaText(seconds: Long): String = when {
    seconds < 60 -> "${seconds}s"
    seconds < 3600 -> "${seconds / 60}m ${(seconds % 60).toString().padStart(2, '0')}s"
    else -> "${seconds / 3600}h ${((seconds % 3600) / 60).toString().padStart(2, '0')}m"
}

/** The one-line state under the name. */
fun rowProgress(task: DownloadTask): Float =
    if (task.postProcessLabel != null && task.postProcessProgress >= 0f) task.postProcessProgress else task.progress

fun taskStateLine(task: DownloadTask, speedUnit: String, includeSize: Boolean = true): String {
    val pct = (task.progress.coerceIn(0f, 1f) * 100).toInt()
    val size = if (includeSize) formatTaskRowSize(task).takeIf { it.isNotEmpty() && it != "—" } else null
    if (task.isPreparingFile()) {
        val step = localizeStep(STEP_PREPARING_FILE)
        return if (task.totalBytes > 0L) "$step · ${formatBytes(task.downloadedBytes)} / ${formatBytes(task.totalBytes)}" else step
    }
    if (task.waitingForWifi && task.scheduledAtMs <= currentEpochMs()) {
        return LocalizationManager.Strings.waitingForWifi
    }
    if (task.waitingInQueue) {
        return if (task.scheduledAtMs > currentEpochMs()) LocalizationManager.Strings.homeStartsAt(
            formatLocalSchedule(task.scheduledAtMs)
        )
        else if (task.queuePosition > 0) LocalizationManager.Strings.homeWaitingInQueuePosition(task.queuePosition) else LocalizationManager.Strings.homeWaitingInQueue
    }
    // (A property of another module's class is not smart-cast: read it once.)
    val postLabel = task.postProcessLabel
    if (postLabel != null) return localizeStep(postLabel)
    return when {
        task.status == DownloadStatus.CONNECTING -> LocalizationManager.Strings.homeConnecting
        task.status == DownloadStatus.QUEUED -> LocalizationManager.Strings.homeStarting
        task.status == DownloadStatus.DOWNLOADING -> buildString {
            append("$pct%")
            if (size != null) append(" · ").append(size)
            task.currentStepText?.takeIf {
                it.startsWith("Step") || it.startsWith("Merging") ||
                    it.startsWith("Clipping") || it.startsWith("Downloading ")
            }
                ?.let { append(" · ").append(localizeStep(it.substringBefore(" ("))) }
            if (task.downloadSpeedBytesPerSec > 0) append(" · ").append(
                formatSpeed(
                    task.downloadSpeedBytesPerSec,
                    speedUnit
                )
            )
            task.etaSeconds()
                ?.let { append(" · ").append(LocalizationManager.Strings.homeTimeLeft(etaText(it))) }
        }

        task.status == DownloadStatus.PAUSED && task.retainedSection != null ->
            if (task.retainedSection == RetainedSectionState.BOUNDED) LocalizationManager.Strings.clipTimingBound else LocalizationManager.Strings.clipCheckSaved
        task.status == DownloadStatus.PAUSED -> {
            val base = LocalizationManager.Strings.homePausedState(pct, task.canResume() == false)
            if (size != null) "$base · $size" else base
        }

        task.status == DownloadStatus.ERROR -> {
            val classified = com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier.classify(task)?.listSummary
            LocalizationManager.Strings.homeFailedState(classified)
        }
        task.status == DownloadStatus.COMPLETED ->
            task.clipTimingNotice ?: LocalizationManager.Strings.homeCompletedState(if (includeSize && task.totalBytes > 0) formatBytes(task.totalBytes) else null)

        else -> task.status.name.lowercase().replaceFirstChar { it.uppercase() }
    }
}

private fun sizeText(task: DownloadTask): String = formatTaskRowSize(task).ifEmpty { "—" }

/** What the round button on a row does, and its label. */
enum class RowAction { PAUSE, RESUME, START_NOW, OPEN, NONE }

fun rowActionFor(task: DownloadTask): RowAction = when {
    task.waitingInQueue -> RowAction.START_NOW
    task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.CONNECTING ||
            task.status == DownloadStatus.QUEUED -> RowAction.PAUSE

    com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier.canResumeFromRow(task) -> RowAction.RESUME
    task.status == DownloadStatus.COMPLETED -> RowAction.OPEN
    else -> RowAction.NONE
}

@Composable
private fun barColor(task: DownloadTask): Color = when {
    task.status == DownloadStatus.ERROR -> MaterialTheme.colorScheme.error
    task.status == DownloadStatus.COMPLETED -> Color(0xFF34D399)
    task.isPreparingFile() -> MaterialTheme.colorScheme.primary
    task.status == DownloadStatus.PAUSED || task.waitingInQueue -> Color(0xFFFBBF24)
    else -> MaterialTheme.colorScheme.primary
}

@Composable
private fun KindSquare(tag: String, size: Int) {
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(RoundedCornerShape((size / 4).dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            tag.take(4),
            fontSize = 9.sp,
            fontWeight = FontWeight.ExtraBold,
            color = kindColor(tag)
        )
    }
}

@Composable
private fun ThinBar(fraction: Float, color: Color, height: Int = 5, indeterminate: Boolean = false) {
    if (indeterminate) {
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth().height(height.dp).clip(RoundedCornerShape(height.dp)),
            color = color,
            trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
        )
        return
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height.dp)
            .clip(RoundedCornerShape(height.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .clip(RoundedCornerShape(height.dp))
                .background(color)
        )
    }
}

private typealias RowIcon = androidx.compose.ui.graphics.drawscope.DrawScope.(Float, Color) -> Unit

private fun androidx.compose.ui.graphics.drawscope.DrawScope.iconLine(
    u: Float, tint: Color, x1: Float, y1: Float, x2: Float, y2: Float
) = drawLine(
    tint,
    androidx.compose.ui.geometry.Offset(x1 * u, y1 * u),
    androidx.compose.ui.geometry.Offset(x2 * u, y2 * u),
    2f * u,
    androidx.compose.ui.graphics.StrokeCap.Round
)

private val PlayIcon: RowIcon = { u, tint ->
    val path = androidx.compose.ui.graphics.Path().apply {
        moveTo(7.5f * u, 5f * u)
        lineTo(19f * u, 12f * u)
        lineTo(7.5f * u, 19f * u)
        close()
    }
    drawPath(path, tint)
    drawPath(
        path, tint,
        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.4f * u, join = androidx.compose.ui.graphics.StrokeJoin.Round)
    )
}

private val PauseIcon: RowIcon = { u, tint ->
    drawRoundRect(
        tint, androidx.compose.ui.geometry.Offset(6f * u, 5f * u),
        androidx.compose.ui.geometry.Size(4f * u, 14f * u), androidx.compose.ui.geometry.CornerRadius(1.3f * u)
    )
    drawRoundRect(
        tint, androidx.compose.ui.geometry.Offset(14f * u, 5f * u),
        androidx.compose.ui.geometry.Size(4f * u, 14f * u), androidx.compose.ui.geometry.CornerRadius(1.3f * u)
    )
}

private val DownloadIcon: RowIcon = { u, tint ->
    val wide = 2.4f
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(
        tint,
        androidx.compose.ui.geometry.Offset(x1 * u, y1 * u),
        androidx.compose.ui.geometry.Offset(x2 * u, y2 * u),
        wide * u,
        androidx.compose.ui.graphics.StrokeCap.Round
    )
    line(12f, 4f, 12f, 15f)
    line(7f, 10f, 12f, 15f)
    line(17f, 10f, 12f, 15f)
    line(5f, 20f, 19f, 20f)
}

private val OpenIcon: RowIcon = { u, tint ->
    val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
    fun x(v: Float) = if (rtl) 24f - v else v
    iconLine(u, tint, x(10f), 4f, x(4f), 4f)
    iconLine(u, tint, x(4f), 4f, x(4f), 20f)
    iconLine(u, tint, x(4f), 20f, x(20f), 20f)
    iconLine(u, tint, x(20f), 20f, x(20f), 14f)
    iconLine(u, tint, x(10f), 14f, x(20f), 4f)
    iconLine(u, tint, x(14f), 4f, x(20f), 4f)
    iconLine(u, tint, x(20f), 4f, x(20f), 10f)
}

private val CompressIcon: RowIcon = { u, tint ->
    iconLine(u, tint, 4f, 12f, 20f, 12f)
    iconLine(u, tint, 12f, 2f, 12f, 8f)
    iconLine(u, tint, 8.5f, 5f, 12f, 8.5f)
    iconLine(u, tint, 15.5f, 5f, 12f, 8.5f)
    iconLine(u, tint, 12f, 22f, 12f, 16f)
    iconLine(u, tint, 8.5f, 19f, 12f, 15.5f)
    iconLine(u, tint, 15.5f, 19f, 12f, 15.5f)
}

private val ExtractIcon: RowIcon = { u, tint ->
    iconLine(u, tint, 4f, 3f, 20f, 3f)
    iconLine(u, tint, 20f, 3f, 20f, 21f)
    iconLine(u, tint, 20f, 21f, 4f, 21f)
    iconLine(u, tint, 4f, 21f, 4f, 3f)
    iconLine(u, tint, 12f, 3f, 12f, 6f)
    iconLine(u, tint, 12f, 8f, 12f, 11f)
    iconLine(u, tint, 12f, 13f, 12f, 15f)
    iconLine(u, tint, 9.5f, 15f, 14.5f, 15f)
    iconLine(u, tint, 14.5f, 15f, 14.5f, 19f)
    iconLine(u, tint, 14.5f, 19f, 9.5f, 19f)
    iconLine(u, tint, 9.5f, 19f, 9.5f, 15f)
}

@Composable
private fun RowIconButton(
    sizeDp: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: RowIcon
) {
    val tint = MaterialTheme.colorScheme.primary
    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.10f))
            .border(1.dp, tint.copy(alpha = 0.55f), CircleShape)
            .clickable(onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        androidx.compose.foundation.Canvas(modifier = Modifier.size((sizeDp * 0.46f).dp)) {
            icon(size.width / 24f, tint)
        }
    }
}

@Composable
private fun ExtractActionButton(sizeDp: Int, onClick: () -> Unit) =
    RowIconButton(sizeDp, LocalizationManager.Strings.extractNow, onClick, icon = ExtractIcon)

@Composable
private fun CompressActionButton(sizeDp: Int, onClick: () -> Unit) =
    RowIconButton(sizeDp, LocalizationManager.Strings.audioCompressTitle, onClick, Modifier.padding(end = 8.dp), CompressIcon)

@Composable
private fun QuickActionButton(action: RowAction, sizeDp: Int, play: Boolean = false, onClick: () -> Unit) {
    if (action == RowAction.NONE) {
        Spacer(modifier = Modifier.width(sizeDp.dp)); return
    }
    val label = when (action) {
        RowAction.PAUSE -> LocalizationManager.Strings.pause
        RowAction.RESUME -> LocalizationManager.Strings.resume
        RowAction.START_NOW -> LocalizationManager.Strings.homeStartNow
        RowAction.OPEN -> LocalizationManager.Strings.open
        RowAction.NONE -> ""
    }
    val icon: RowIcon = when (action) {
        RowAction.PAUSE -> PauseIcon
        RowAction.RESUME, RowAction.START_NOW -> DownloadIcon
        RowAction.OPEN -> if (play) PlayIcon else OpenIcon
        RowAction.NONE -> PlayIcon
    }
    RowIconButton(sizeDp, label, onClick, icon = icon)
}

/**
 * One download as a row. Wide screens get columns (size, progress, speed, time left); narrow
 * ones get a compact card with the state line and a bar underneath.
 */
@Composable
fun TaskRow(
    task: DownloadTask,
    selected: Boolean,
    speedDisplayUnit: String,
    onClick: () -> Unit,
    onQuickAction: (RowAction) -> Unit,
    checked: Boolean = false,
    selectionMode: Boolean = false,
    onCheckedChange: (Boolean) -> Unit = {},
    onLongClick: () -> Unit = {},
    onCtrlClick: (() -> Unit)? = null,
    onShiftClick: (() -> Unit)? = null,
    onPriorityChanged: (Int) -> Unit = {},
    onCompress: (() -> Unit)? = null,
    onExtract: (() -> Unit)? = null,
    rowMenu: (@Composable () -> Unit)? = null,
    fileMissing: Boolean = false
) {
    val windowInfo = androidx.compose.ui.platform.LocalWindowInfo.current
    val windowWidth = with(androidx.compose.ui.platform.LocalDensity.current) { windowInfo.containerSize.width.toDp() }
    val name = decodeUnicodeText(task.fileName.ifBlank {
        com.michelle.raouf.fetch_jet.feature.http_downloader.displayUrl(task.url).substringBefore('?').substringAfterLast('/')
    }).trim()
    val tag = taskKindTag(task)
    val action = rowActionFor(task)
    val accent = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(12.dp)
    val container = if (selected) accent.copy(alpha = 0.09f) else MaterialTheme.colorScheme.surface
    val border = if (selected) BorderStroke(1.dp, accent.copy(alpha = 0.45f))
    else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    val stateColor = when {
        fileMissing || task.status == DownloadStatus.ERROR -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 720.dp
        val stateLine = if (fileMissing) com.michelle.raouf.fetch_jet.presentation.dashboard.missingFileLine()
        else taskStateLine(task, speedDisplayUnit, includeSize = !wide)
        Surface(
            shape = shape,
            color = container,
            border = border,
            modifier = Modifier.fillMaxWidth().clip(shape).combinedClickable(
                onClick = {
                    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
                    val keys = windowInfo.keyboardModifiers
                    when {
                        (keys.isCtrlPressed || keys.isMetaPressed) && onCtrlClick != null -> onCtrlClick()
                        keys.isShiftPressed && onShiftClick != null -> onShiftClick()
                        selectionMode -> onCheckedChange(!checked)
                        else -> onClick()
                    }
                },
                onLongClick = onLongClick
            )
        ) {
            rowMenu?.invoke()
            if (wide) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = onCheckedChange,
                        modifier = Modifier.size(24.dp)
                    )
                    KindSquare(tag, 34)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            name,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            stateLine,
                            fontSize = 11.sp,
                            color = stateColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    Text(
                        sizeText(task),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(76.dp),
                        maxLines = 1
                    )
                    Column(modifier = Modifier.width(140.dp)) {
                        ThinBar(rowProgress(task), barColor(task), indeterminate = task.isPreparingFile())
                        Text(
                            if (task.status == DownloadStatus.COMPLETED && task.postProcessLabel == null) "100%" else "${
                                (rowProgress(task).coerceIn(
                                    0f,
                                    1f
                                ) * 100).toInt()
                            }%",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                    }
                    Text(
                        if (task.status == DownloadStatus.DOWNLOADING && task.downloadSpeedBytesPerSec > 0)
                            formatSpeed(task.downloadSpeedBytesPerSec, speedDisplayUnit) else "—",
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.width(84.dp), maxLines = 1
                    )
                    Text(
                        task.etaSeconds()?.let { etaText(it) } ?: "—",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(64.dp), maxLines = 1
                    )
                    if (task.status != DownloadStatus.COMPLETED) {
                        PriorityChip(task.priority) { onPriorityChanged(nextPriority(task.priority)) }
                    }
                    if (onCompress != null) CompressActionButton(34, onCompress)
                    if (onExtract != null) ExtractActionButton(34, onExtract)
                    else QuickActionButton(action, 34, play = taskKindTag(task) in setOf("VID", "AUD")) { onQuickAction(action) }
                }
            } else {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (selectionMode) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = onCheckedChange,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                        }
                        KindSquare(tag, 40)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                name,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                stateLine,
                                fontSize = 12.sp,
                                color = stateColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 3.dp)
                            )
                        }
                        if (task.status != DownloadStatus.COMPLETED) {
                            Spacer(modifier = Modifier.width(8.dp))
                            PriorityChip(task.priority) { onPriorityChanged(nextPriority(task.priority)) }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        if (!selectionMode && onCompress != null && windowWidth >= 680.dp) CompressActionButton(44, onCompress)
                        if (!selectionMode && onExtract != null) ExtractActionButton(44, onExtract)
                        else if (!selectionMode) QuickActionButton(action, 44, play = taskKindTag(task) in setOf("VID", "AUD")) { onQuickAction(action) }
                    }
                    if (task.status != DownloadStatus.COMPLETED || task.postProcessLabel != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        ThinBar(rowProgress(task), barColor(task), indeterminate = task.isPreparingFile())
                    }
                }
            }
        }
    }
}

/** A saved playlist in the downloads list: one row for all its videos. */
@Composable
fun PlaylistGroupRow(
    group: com.michelle.raouf.fetch_jet.presentation.dashboard.PlaylistGroup,
    speedDisplayUnit: String,
    onClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    checked: Boolean = false,
    selectionMode: Boolean = false,
    onCheckedChange: (Boolean) -> Unit = {},
    onLongClick: () -> Unit = {}
) = TaskGroupRow(
    group, "LIST", group.title, group.summaryText, speedDisplayUnit,
    onClick, onPause, onResume, checked, selectionMode, onCheckedChange, onLongClick
)

/** A destination folder in the downloads list ("group by folder" on): one row for its files. */
@Composable
fun FolderGroupRow(
    group: com.michelle.raouf.fetch_jet.presentation.dashboard.FolderGroup,
    speedDisplayUnit: String,
    onClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    checked: Boolean = false,
    selectionMode: Boolean = false,
    onCheckedChange: (Boolean) -> Unit = {},
    onLongClick: () -> Unit = {}
) = TaskGroupRow(
    group, "DIR", group.label, group.summaryText, speedDisplayUnit,
    onClick, onPause, onResume, checked, selectionMode, onCheckedChange, onLongClick
)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TaskGroupRow(
    group: com.michelle.raouf.fetch_jet.presentation.dashboard.TaskGroupStats,
    tag: String,
    title: String,
    summary: String,
    speedDisplayUnit: String,
    onClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    checked: Boolean,
    selectionMode: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onLongClick: () -> Unit
) {
    val status = group.status
    val progress = group.progress.let { if (it.isNaN()) 0f else it.coerceIn(0f, 1f) }
    val shape = RoundedCornerShape(12.dp)
    val stateColor = if (status == com.michelle.raouf.fetch_jet.presentation.dashboard.PlaylistGroupStatus.SOME_FAILED)
        MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    val bar = when (status) {
        com.michelle.raouf.fetch_jet.presentation.dashboard.PlaylistGroupStatus.DONE -> Color(0xFF34D399)
        com.michelle.raouf.fetch_jet.presentation.dashboard.PlaylistGroupStatus.PAUSED -> Color(0xFFFBBF24)
        com.michelle.raouf.fetch_jet.presentation.dashboard.PlaylistGroupStatus.SOME_FAILED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
    }
    val size = when {
        group.totalBytes > 0 && status != com.michelle.raouf.fetch_jet.presentation.dashboard.PlaylistGroupStatus.DONE ->
            formatBytes(group.downloadedBytes) + " / " + formatBytes(group.totalBytes)
        group.totalBytes > 0 -> formatBytes(group.totalBytes)
        else -> "—"
    }
    val action = when {
        group.canPause -> RowAction.PAUSE
        group.canResume -> RowAction.RESUME
        else -> RowAction.NONE
    }
    val onAction = {
        when (action) {
            RowAction.PAUSE -> onPause()
            RowAction.RESUME -> onResume()
            else -> onClick()
        }
    }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 720.dp
        Surface(
            shape = shape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth().clip(shape).combinedClickable(
                onClick = { if (selectionMode) onCheckedChange(!checked) else onClick() },
                onLongClick = onLongClick
            )
        ) {
            if (wide) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Checkbox(checked = checked, onCheckedChange = onCheckedChange, modifier = Modifier.size(24.dp))
                    KindSquare(tag, 34)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(summary, fontSize = 11.sp, color = stateColor, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp))
                    }
                    Text(size, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(76.dp), maxLines = 1)
                    Column(modifier = Modifier.width(140.dp)) {
                        ThinBar(progress, bar)
                        Text("${(progress * 100).toInt()}%", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 3.dp))
                    }
                    Text(
                        if (group.speed > 0) formatSpeed(group.speed, speedDisplayUnit) else "—",
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(84.dp), maxLines = 1
                    )
                    Text("—", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(64.dp), maxLines = 1)
                    QuickActionButton(action, 34) { onAction() }
                }
            } else {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (selectionMode) {
                            Checkbox(checked = checked, onCheckedChange = onCheckedChange, modifier = Modifier.size(24.dp))
                            Spacer(modifier = Modifier.width(12.dp))
                        }
                        KindSquare(tag, 40)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                summary + " · " + size + (if (group.speed > 0) " · " + formatSpeed(group.speed, speedDisplayUnit) else ""),
                                fontSize = 12.sp, color = stateColor, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 3.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        if (!selectionMode) QuickActionButton(action, 44) { onAction() }
                    }
                    if (status != com.michelle.raouf.fetch_jet.presentation.dashboard.PlaylistGroupStatus.DONE) {
                        Spacer(modifier = Modifier.height(10.dp))
                        ThinBar(progress, bar)
                    }
                }
            }
        }
    }
}

/** Normal -> High -> Low -> Normal, matching the torrent file priority chip. */
private fun nextPriority(current: Int): Int = when {
    current > 0 -> -1
    current < 0 -> 0
    else -> 1
}

/** Small tappable priority badge shown on each active row; one tap cycles High/Normal/Low. */
@Composable
private fun PriorityChip(priority: Int, onCycle: () -> Unit) {
    val label = when {
        priority > 0 -> LocalizationManager.Strings.priorityHigh
        priority < 0 -> LocalizationManager.Strings.priorityLow
        else -> LocalizationManager.Strings.priorityNormal
    }
    val color = when {
        priority > 0 -> Color(0xFFEF4444)
        priority < 0 -> Color(0xFF3B82F6)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        onClick = onCycle,
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.15f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.4f))
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

/** Header of the wide list: the column names above the rows. */
@Composable
fun TaskRowsHeader(
    allChecked: Boolean = false,
    someChecked: Boolean = false,
    onCheckAll: (Boolean) -> Unit = {}
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        if (maxWidth < 720.dp) return@BoxWithConstraints
        val style = MaterialTheme.typography.labelSmall
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TriStateCheckbox(
                state = when {
                    allChecked -> ToggleableState.On
                    someChecked -> ToggleableState.Indeterminate
                    else -> ToggleableState.Off
                },
                onClick = { onCheckAll(!allChecked) },
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(34.dp))
            Text(
                LocalizationManager.Strings.homeColumnName,
                style = style,
                color = color,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Text(
                LocalizationManager.Strings.homeColumnSize,
                style = style,
                color = color,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(76.dp)
            )
            Text(
                LocalizationManager.Strings.homeColumnProgress,
                style = style,
                color = color,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(140.dp)
            )
            Text(
                LocalizationManager.Strings.homeColumnSpeed,
                style = style,
                color = color,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(84.dp)
            )
            Text(
                LocalizationManager.Strings.homeColumnLeft,
                style = style,
                color = color,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(64.dp)
            )
            Spacer(modifier = Modifier.width(34.dp))
        }
    }
}

/** Sidebar filters of the wide layout: by state, then by type. */
enum class SideFilter {
    ALL,
    DOWNLOADING,
    WAITING,
    PAUSED,
    COMPLETED,
    FAILED,
    MEDIA,
    FILES,
    TORRENTS;

    val label: String
        get() = when (this) {
            ALL -> LocalizationManager.Strings.homeFilterAllDownloads
            DOWNLOADING -> LocalizationManager.Strings.homeFilterDownloading
            WAITING -> LocalizationManager.Strings.homeFilterWaiting
            PAUSED -> LocalizationManager.Strings.homeFilterPaused
            COMPLETED -> LocalizationManager.Strings.homeFilterCompleted
            FAILED -> LocalizationManager.Strings.homeFilterFailed
            MEDIA -> LocalizationManager.Strings.homeFilterMedia
            FILES -> LocalizationManager.Strings.homeFilterFiles
            TORRENTS -> LocalizationManager.Strings.homeFilterTorrents
        }

    fun matches(t: DownloadTask): Boolean = when (this) {
        ALL -> true
        DOWNLOADING -> !t.waitingInQueue && (t.status == DownloadStatus.DOWNLOADING ||
                t.status == DownloadStatus.CONNECTING || t.status == DownloadStatus.QUEUED)

        WAITING -> t.waitingInQueue
        PAUSED -> !t.waitingInQueue && (t.status == DownloadStatus.PAUSED || t.status == DownloadStatus.IDLE)
        COMPLETED -> t.status == DownloadStatus.COMPLETED
        FAILED -> t.status == DownloadStatus.ERROR
        MEDIA -> t.engineType == EngineType.MEDIA_STREAM
        FILES -> t.engineType == EngineType.HTTP_DIRECT
        TORRENTS -> t.engineType == EngineType.BITTORRENT
    }
}
