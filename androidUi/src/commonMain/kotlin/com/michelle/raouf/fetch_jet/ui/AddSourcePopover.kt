package com.michelle.raouf.fetch_jet.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.tbib.kmp_localization.LocalizationManager

internal enum class AddSourceOption {
    ADD_LINK,
    OPEN_BROWSER
}

internal data class AddSourcePopoverState(val expanded: Boolean = false) {
    fun open(): AddSourcePopoverState = copy(expanded = true)
    fun dismiss(): AddSourcePopoverState = copy(expanded = false)
    fun onAddDialogVisibleChanged(visible: Boolean): AddSourcePopoverState =
        if (visible) dismiss() else this

    fun select(option: AddSourceOption): Pair<AddSourcePopoverState, AddSourceOption> =
        dismiss() to option
}

@Composable
internal fun AddSourceAnchoredPopup(
    expanded: Boolean,
    aboveAnchor: Boolean,
    onDismiss: () -> Unit,
    onSelect: (AddSourceOption) -> Unit
) {
    if (!expanded) return
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val offset = with(density) {
        IntOffset(
            x = if (aboveAnchor) {
                (if (isRtl) 10.dp else (-10).dp).roundToPx()
            } else {
                0
            },
            y = if (aboveAnchor) (-78).dp.roundToPx() else 52.dp.roundToPx()
        )
    }
    Popup(
        alignment = if (aboveAnchor) Alignment.BottomEnd else Alignment.TopEnd,
        offset = offset,
        onDismissRequest = onDismiss,
        properties = PopupProperties(
            focusable = true,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        AddSourcePopoverContent(
            onAddLink = { onSelect(AddSourceOption.ADD_LINK) },
            onOpenBrowser = { onSelect(AddSourceOption.OPEN_BROWSER) }
        )
    }
}

@Composable
internal fun AddSourcePopoverContent(
    onAddLink: () -> Unit,
    onOpenBrowser: () -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalizationManager.Strings
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.widthIn(min = 196.dp, max = 260.dp)
    ) {
        Column {
            AddSourcePopoverRow(
                label = strings.addSourceAddLink,
                onClick = onAddLink,
                icon = { LinkIcon(MaterialTheme.colorScheme.primary) }
            )
            HorizontalDivider(
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            )
            AddSourcePopoverRow(
                label = strings.addSourceOpenBrowser,
                onClick = onOpenBrowser,
                icon = { GlobeIcon(MaterialTheme.colorScheme.primary) }
            )
        }
    }
}

@Composable
private fun AddSourcePopoverRow(
    label: String,
    onClick: () -> Unit,
    icon: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        icon()
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}

@Composable
private fun LinkIcon(color: Color) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
        val w = size.width * 0.44f
        val h = size.height * 0.28f
        val r = h / 2f
        rotate(degrees = -45f) {
            drawRoundRect(
                color = color,
                topLeft = Offset(size.width * 0.08f, (size.height - h) / 2f),
                size = Size(w, h),
                cornerRadius = CornerRadius(r, r),
                style = stroke
            )
            drawRoundRect(
                color = color,
                topLeft = Offset(size.width * 0.48f, (size.height - h) / 2f),
                size = Size(w, h),
                cornerRadius = CornerRadius(r, r),
                style = stroke
            )
            drawLine(
                color = color,
                start = Offset(size.width * 0.36f, size.height / 2f),
                end = Offset(size.width * 0.64f, size.height / 2f),
                strokeWidth = stroke.width,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
private fun GlobeIcon(color: Color) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val sw = 1.7.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round)
        val r = size.minDimension * 0.42f
        val cx = size.width / 2f
        val cy = size.height / 2f
        drawCircle(color = color, radius = r, center = Offset(cx, cy), style = stroke)
        drawOval(
            color = color,
            topLeft = Offset(cx - r * 0.46f, cy - r),
            size = Size(r * 0.92f, r * 2f),
            style = Stroke(width = sw * 0.9f)
        )
        drawLine(
            color = color,
            start = Offset(cx - r, cy),
            end = Offset(cx + r, cy),
            strokeWidth = sw * 0.9f
        )
        val latY = r * 0.52f
        val latHalfW = kotlin.math.sqrt((r * r - latY * latY).coerceAtLeast(0f))
        drawLine(
            color = color,
            start = Offset(cx - latHalfW, cy - latY),
            end = Offset(cx + latHalfW, cy - latY),
            strokeWidth = sw * 0.75f
        )
        drawLine(
            color = color,
            start = Offset(cx - latHalfW, cy + latY),
            end = Offset(cx + latHalfW, cy + latY),
            strokeWidth = sw * 0.75f
        )
    }
}
