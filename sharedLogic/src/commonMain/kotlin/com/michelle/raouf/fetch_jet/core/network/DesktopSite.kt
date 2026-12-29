package com.michelle.raouf.fetch_jet.core.network

private val siteAuthority = Regex("""([A-Za-z0-9.-]{1,253})(?::([0-9]{1,5}))?""")
private val siteLabel = Regex("""[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?""")

internal fun desktopOrigin(url: String): String? {
    if (url.isBlank() || validatedBridgeAudioUrl(url) != url) return null
    val authority = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
    val match = siteAuthority.matchEntire(authority) ?: return null
    val host = match.groupValues[1].lowercase()
    val labels = host.split('.')
    if (labels.any { !siteLabel.matches(it) }) return null
    if (labels.last().all { it.isDigit() } || labels.last().startsWith("0x")) {
        if (labels.size != 4 || labels.any { it.toIntOrNull() !in 0..255 || it.length > 1 && it.startsWith('0') }) return null
    }
    val scheme = url.substringBefore("://").lowercase()
    val port = match.groupValues[2].ifEmpty { if (scheme == "https") "443" else "80" }.toInt()
    if (port !in 1..65535) return null
    return CapturedHeaders.originOf(url)?.takeIf { it == "$scheme://$host:$port" }
}

class DesktopSiteChoice internal constructor(
    val enabled: Boolean,
    private val change: (String) -> Boolean
) {
    private var used = false

    fun toggle(liveUrl: String): Boolean {
        if (used) return false
        used = true
        return change(liveUrl)
    }
}

object DesktopSite {
    private val platform = Regex("""\([^()]*Android[^()]*\)""")

    fun userAgent(original: String, enabled: Boolean): String {
        if (!enabled || !platform.containsMatchIn(original)) return original
        return platform.replaceFirst(original, "(X11; Linux x86_64)")
            .replace(" Version/4.0 ", " ").replace(" Mobile Safari/", " Safari/")
    }

    fun label(locale: String): String = when (locale.take(2).lowercase()) {
        "ar" -> "عرض نسخة سطح المكتب لهذا الموقع"
        "de" -> "Desktopansicht für diese Website"
        "es" -> "Versión de escritorio para este sitio"
        "fa" -> "نسخهٔ دسکتاپ این سایت"
        "fr" -> "Version pour ordinateur de ce site"
        "hi" -> "इस साइट का डेस्कटॉप संस्करण"
        "id" -> "Versi desktop situs ini"
        "it" -> "Versione desktop per questo sito"
        "ja" -> "このサイトのデスクトップ版"
        "ko" -> "이 사이트의 데스크톱 버전"
        "pt" -> "Versão para computador deste site"
        "ru" -> "Версия для компьютера для этого сайта"
        "tr" -> "Bu sitenin masaüstü sürümü"
        "zh" -> "此网站的桌面版"
        else -> "Desktop version for this site"
    }
}
