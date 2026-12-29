package com.michelle.raouf.fetch_jet.core.network

class PageFindRequest internal constructor(val text: String, val direction: Int, internal val revision: Int)

class PageFind(private val tabs: BrowserTabs) {
    private val lease = tabs.generation
    private var revision = 0
    private var query = ""
    private var outstanding: PageFindRequest? = null
    private var queued = false
    private var index = 0
    private var total = 0
    private val valid get() = lease == tabs.generation
    val counter get() = when {
        !valid || query.isEmpty() -> ""
        queued || outstanding != null -> "…"
        total == 0 -> "0/0"
        else -> "$index/$total"
    }
    val canMove get() = valid && !queued && outstanding == null && total > 1

    fun change(text: String) {
        revision++
        query = text.takeIf { valid && it.isNotBlank() && it.length <= 256 }.orEmpty()
        queued = query.isNotEmpty()
        index = 0
        total = 0
    }

    fun poll(direction: Int): PageFindRequest? {
        if (!valid || outstanding != null || query.isEmpty()) return null
        if (direction == 0 && !queued || direction != 0 && (!canMove || direction !in -1..1)) return null
        queued = false
        return PageFindRequest(query, direction, revision).also { outstanding = it }
    }

    fun finish(request: PageFindRequest, ordinal: Int, count: Int): Boolean {
        if (request !== outstanding) return false
        outstanding = null
        if (!valid || request.revision != revision) return false
        if (count < 0 || (count > 0 && ordinal !in 0 until count)) {
            change("")
            return false
        }
        total = count
        index = if (count == 0) 0 else ordinal + 1
        return true
    }
}

class PageFindLabels(locale: String) {
    private val labels = when (locale.take(2).lowercase()) {
        "ar" -> "بحث في الصفحة|السابق|التالي|مسح"
        "de" -> "Auf Seite suchen|Vorheriger Treffer|Nächster Treffer|Leeren"
        "es" -> "Buscar en la página|Anterior|Siguiente|Borrar"
        "fa" -> "یافتن در صفحه|قبلی|بعدی|پاک کردن"
        "fr" -> "Rechercher dans la page|Précédent|Suivant|Effacer"
        "hi" -> "पेज में खोजें|पिछला|अगला|साफ़ करें"
        "id" -> "Cari di halaman|Sebelumnya|Berikutnya|Hapus"
        "it" -> "Trova nella pagina|Precedente|Successivo|Cancella"
        "ja" -> "ページ内検索|前へ|次へ|消去"
        "ko" -> "페이지에서 찾기|이전|다음|지우기"
        "pt" -> "Localizar na página|Anterior|Próximo|Limpar"
        "ru" -> "Найти на странице|Предыдущее|Следующее|Очистить"
        "tr" -> "Sayfada bul|Önceki|Sonraki|Temizle"
        "zh" -> "在页面中查找|上一个|下一个|清除"
        else -> "Find in page|Previous|Next|Clear"
    }.split('|')
    val title = labels[0]
    val previous = labels[1]
    val next = labels[2]
    val clear = labels[3]
}
