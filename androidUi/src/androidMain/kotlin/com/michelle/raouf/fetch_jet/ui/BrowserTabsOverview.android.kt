package com.michelle.raouf.fetch_jet.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import com.michelle.raouf.fetch_jet.theme.FetchJetTheme
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class BrowserTabCard(val id: Int, val domain: String)

internal fun browserTabsTitle(locale: String) = when (locale.take(2).lowercase()) {
    "ar" -> "علامات التبويب"
    "de" -> "Tabs"
    "es" -> "Pestañas"
    "fa" -> "برگه‌ها"
    "fr" -> "Onglets"
    "hi" -> "टैब"
    "id" -> "Tab"
    "it" -> "Schede"
    "ja" -> "タブ"
    "ko" -> "탭"
    "pt" -> "Abas"
    "ru" -> "Вкладки"
    "tr" -> "Sekmeler"
    "zh" -> "标签页"
    else -> "Tabs"
}

@Composable
internal fun BrowserConnectionMark(verified: Boolean) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(18.dp).semantics { contentDescription = if (verified) "HTTPS" else "—" }) {
        val stroke = Stroke(1.5.dp.toPx())
        if (verified) {
            drawArc(color, 180f, 180f, false, Offset(5.dp.toPx(), 1.dp.toPx()), Size(8.dp.toPx(), 11.dp.toPx()), style = stroke)
            drawRoundRect(color, Offset(2.dp.toPx(), 7.dp.toPx()), Size(14.dp.toPx(), 10.dp.toPx()), style = stroke)
        } else {
            drawCircle(color, size.minDimension / 2 - 1.dp.toPx(), style = stroke)
            drawLine(color, Offset(center.x, 5.dp.toPx()), Offset(center.x, 10.dp.toPx()), stroke.width, StrokeCap.Round)
            drawCircle(color, 1.dp.toPx(), Offset(center.x, 13.dp.toPx()))
        }
    }
}

@Composable
internal fun BrowserTabCount(count: Int, title: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp).semantics { contentDescription = "$title ($count)" }) {
        Surface(shape = RoundedCornerShape(4.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurfaceVariant),
            color = MaterialTheme.colorScheme.surface) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                Text(count.toString(), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun BrowserTabsOverview(
    cards: List<BrowserTabCard>, active: Int, title: String, newLabel: String,
    closeLabel: String, doneLabel: String, canCreate: Boolean,
    onDone: () -> Unit, onNew: () -> Unit, onSelect: (Int) -> Unit, onClose: (Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                Text(cards.size.toString(), style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp))
                TextButton(onClick = onDone, modifier = Modifier.heightIn(min = 48.dp)) { Text(doneLabel) }
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(260.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                itemsIndexed(cards, key = { _, card -> card.id }) { index, card ->
                    val chosen = card.id == active
                    Surface(
                        color = if (chosen) colors.surfaceVariant else colors.surface,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, colors.outlineVariant)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Row(
                                Modifier.weight(1f).heightIn(min = 64.dp)
                                    .semantics { selected = chosen }
                                    .clickable { onSelect(card.id) }
                                    .padding(start = 12.dp, top = 12.dp, bottom = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                                    if (chosen) {
                                        val tint = colors.primary
                                        Canvas(Modifier.size(16.dp)) {
                                            drawLine(tint, Offset(2.dp.toPx(), 8.dp.toPx()),
                                                Offset(6.dp.toPx(), 12.dp.toPx()), 1.5.dp.toPx(), StrokeCap.Round)
                                            drawLine(tint, Offset(6.dp.toPx(), 12.dp.toPx()),
                                                Offset(14.dp.toPx(), 4.dp.toPx()), 1.5.dp.toPx(), StrokeCap.Round)
                                        }
                                    } else {
                                        Text((index + 1).toString(), color = colors.onSurfaceVariant,
                                            style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                Text(card.domain, modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        textDirection = TextDirection.ContentOrLtr,
                                        letterSpacing = 0.sp
                                    ))
                            }
                            IconButton(onClick = { onClose(card.id) },
                                modifier = Modifier.size(48.dp).semantics { contentDescription = "$closeLabel ${index + 1}" }) {
                                val tint = colors.onSurfaceVariant
                                Canvas(Modifier.size(16.dp)) {
                                    val inset = 3.dp.toPx()
                                    drawLine(tint, Offset(inset,inset), Offset(size.width-inset,size.height-inset),
                                        1.5.dp.toPx(), StrokeCap.Round)
                                    drawLine(tint, Offset(inset,size.height-inset), Offset(size.width-inset,inset),
                                        1.5.dp.toPx(), StrokeCap.Round)
                                }
                            }
                        }
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Button(onClick = onNew, enabled = canCreate,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp)) {
                        val color = LocalContentColor.current
                        Canvas(Modifier.size(16.dp)) {
                            val pen = 1.5.dp.toPx()
                            drawLine(color, Offset(2.dp.toPx(), center.y), Offset(size.width-2.dp.toPx(), center.y), pen, StrokeCap.Round)
                            drawLine(color, Offset(center.x, 2.dp.toPx()), Offset(center.x, size.height-2.dp.toPx()), pen, StrokeCap.Round)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(newLabel)
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 393, heightDp = 800)
@Composable
private fun BrowserTabsOverviewPreview() {
    FetchJetTheme(isDarkMode = false) {
        BrowserTabsOverview(listOf(BrowserTabCard(1, "www.google.com"), BrowserTabCard(2, "developer.android.com")),
            1, "Tabs", "New tab", "Close tab", "Done", true, {}, {}, {}, {})
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 780)
@Composable
private fun BrowserTabsOverviewArabicPreview() {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        FetchJetTheme(isDarkMode = true) {
            BrowserTabsOverview(listOf(BrowserTabCard(1, "www.google.com"), BrowserTabCard(2, "developer.android.com")),
                1, "علامات التبويب", "علامة تبويب جديدة", "إغلاق علامة التبويب", "تم", true, {}, {}, {}, {})
        }
    }
}