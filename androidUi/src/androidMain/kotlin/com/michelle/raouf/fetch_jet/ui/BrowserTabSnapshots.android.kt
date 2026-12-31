package com.michelle.raouf.fetch_jet.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.WindowManager
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class BrowserTabSnapshots<T : Any> {
    private var pages by mutableStateOf<Map<Int, T>>(emptyMap())
    private var revision = 0L

    operator fun get(id: Int) = pages[id]

    fun capture(id: Int, verified: Boolean, secureWindow: Boolean, privateTab: Boolean = false, read: () -> T?) {
        if (secureWindow || privateTab) return clear()
        remove(id)
        if (!verified) return
        val ticket = revision
        val snapshot = read() ?: return
        if (revision != ticket) return
        if (pages.size >= 12) remove(pages.keys.first())
        pages = pages + (id to snapshot)
    }

    fun remove(id: Int) {
        revision++
        if (id in pages) pages = pages - id
    }

    fun clear() {
        revision++
        pages = emptyMap()
    }
}

internal data class TabSnapshot(val title: String, val favicon: Bitmap?, val page: Bitmap?)

internal fun tabDisplayTitle(raw: String?): String =
    raw.orEmpty().take(120).trimEnd { it.isHighSurrogate() }
        .filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
        .trim().takeUnless { "://" in it }.orEmpty()

internal fun WebView.protectsContent(): Boolean {
    val window = rootView.layoutParams as? WindowManager.LayoutParams ?: return true
    return window.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
}

internal fun WebView.tabSnapshot(): TabSnapshot {
    val icon = favicon?.takeUnless { it.isRecycled }?.let { source ->
        runCatching {
            Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawBitmap(source, null, Rect(0, 0, 40, 40), Paint(Paint.FILTER_BITMAP_FLAG))
            }
        }.getOrNull()
    }
    val page = runCatching {
        val scale = 320f / width
        val h = minOf(200, (height * scale).toInt())
        Bitmap.createBitmap(320, h, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.scale(scale, scale)
            canvas.translate(-scrollX.toFloat(), -scrollY.toFloat())
            draw(canvas)
        }
    }.getOrNull()
    return TabSnapshot(tabDisplayTitle(title), icon, page)
}
