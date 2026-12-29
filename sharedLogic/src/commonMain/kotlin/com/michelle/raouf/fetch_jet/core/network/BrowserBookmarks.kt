package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.security.Secrets
import io.ktor.http.Url
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okio.Path.Companion.toPath

@Serializable
class BrowserBookmark internal constructor(val name: String, val url: String)

private val writing = Mutex()
private val codec = ListSerializer(BrowserBookmark.serializer())

private fun safeName(text: String) = text.length in 1..120 && text.isNotBlank() &&
    text.none { it.isISOControl() || it.category == CharCategory.FORMAT || it in "\u2028\u2029" }

private fun canonical(text: String): String? {
    if (text.isBlank() || !restorable(text) || text.any { it.code !in 33..126 }) return null
    val authority = text.substringAfter("://").substringBefore('/')
    if (!authority.matches(Regex("[A-Za-z0-9.-]+(:[0-9]{1,5})?"))) return null
    val parsed = Url(text)
    if (parsed.encodedPath.split('/').any { it == "." || it == ".." }) return null
    if (!parsed.host.all { it.isLetterOrDigit() || it in ".-" }) return null
    if (parsed.port !in 1..65535) return null
    val port = if (parsed.port == parsed.protocol.defaultPort) "" else ":" + parsed.port
    val path = parsed.encodedPath.ifEmpty { "/" }
    val value = parsed.protocol.name.lowercase() + "://" + parsed.host.lowercase() + port + path
    return value.takeIf { restorable(it) && text.substringAfter("://").substringAfter('/', "") == path.drop(1) }
}

class BrowserBookmarks internal constructor(page: String, private val valid: () -> Boolean) {
    private val file = (PathResolver().getSettingsDirectory() + "/browser-bookmarks-v1").toPath()
    private var original: String? = null
    private var usable = false
    val available get() = usable && valid()
    val currentUrl = canonical(page).orEmpty()
    val entries: List<BrowserBookmark> = runCatching {
        original = read()
        val rows = original?.let {
            require(Secrets.isProtected(it))
            Json.decodeFromString(codec, requireNotNull(Secrets.reveal(it)))
        }.orEmpty()
        require(rows.size <= 100 && rows.distinctBy { it.url }.size == rows.size)
        require(rows.all { safeName(it.name) && canonical(it.url) == it.url })
        usable = true
        rows
    }.getOrElse { emptyList() }

    private fun read(): String? {
        val metadata = AppFileSystem.metadataOrNull(file) ?: return null
        require(metadata.isRegularFile && (metadata.size ?: 0) in 1L..600_000L)
        return AppFileSystem.read(file) { readUtf8() }
    }

    private fun fresh() = available && runCatching { original == read() }.getOrDefault(false)

    fun open(entry: BrowserBookmark): String? {
        if (entry !in entries || !fresh()) return null
        usable = false
        return entry.url
    }

    fun save(entry: BrowserBookmark?, name: String, url: String): Boolean {
        if (entry != null && entry !in entries) return false
        val address = canonical(url.trim()) ?: return false
        if (!safeName(name.trim()) || entries.any { it !== entry && it.url == address }) return false
        val item = BrowserBookmark(name.trim(), address)
        return replace(if (entry == null) listOf(item) + entries else entries.map { if (it === entry) item else it })
    }

    fun remove(entry: BrowserBookmark) = entry in entries && replace(entries - entry)

    private fun replace(rows: List<BrowserBookmark>): Boolean {
        if (rows.size > 100 || !writing.tryLock()) return false
        try {
            if (!fresh()) return false
            val temp = "$file.tmp".toPath()
            return runCatching {
                val encrypted = Secrets.protect(Json.encodeToString(codec, rows))
                require(Secrets.isProtected(encrypted) && encrypted.length <= 600_000)
                AppFileSystem.write(temp) { writeUtf8(encrypted) }
                AppFileSystem.atomicMove(temp, file)
                usable = false
                true
            }.getOrElse {
                runCatching { AppFileSystem.delete(temp) }
                false
            }
        } finally {
            writing.unlock()
        }
    }
}

class BookmarkLabels(locale: String) {
    private val words = when (locale.take(2).lowercase()) {
        "ar" -> "الإشارات المرجعية|إضافة إشارة مرجعية|تعديل|تعذّر تنفيذ الطلب. تحقّق من الرابط والتكرار وأعد فتح القائمة."
        "de" -> "Lesezeichen|Lesezeichen hinzufügen|Bearbeiten|Aktion fehlgeschlagen. Link und Duplikate prüfen und Liste erneut öffnen."
        "es" -> "Marcadores|Añadir marcador|Editar|Error. Revisa el enlace y los duplicados y vuelve a abrir la lista."
        "fa" -> "نشانک‌ها|افزودن نشانک|ویرایش|خطا. پیوند و موارد تکراری را بررسی و فهرست را دوباره باز کنید."
        "fr" -> "Favoris|Ajouter un favori|Modifier|Échec. Vérifiez le lien et les doublons puis rouvrez la liste."
        "hi" -> "बुकमार्क|बुकमार्क जोड़ें|बदलें|विफल। लिंक और डुप्लीकेट जाँचें और सूची फिर खोलें।"
        "id" -> "Markah|Tambah markah|Edit|Gagal. Periksa tautan dan duplikat lalu buka kembali daftar."
        "it" -> "Preferiti|Aggiungi preferito|Modifica|Errore. Controlla il link e i duplicati e riapri l’elenco."
        "ja" -> "ブックマーク|ブックマークを追加|編集|失敗しました。リンクと重複を確認し、一覧を開き直してください。"
        "ko" -> "북마크|북마크 추가|수정|실패했습니다. 링크와 중복을 확인하고 목록을 다시 여세요."
        "pt" -> "Favoritos|Adicionar favorito|Editar|Falha. Verifique o link e as duplicatas e reabra a lista."
        "ru" -> "Закладки|Добавить закладку|Изменить|Ошибка. Проверьте ссылку и дубликаты и откройте список заново."
        "tr" -> "Yer imleri|Yer imi ekle|Düzenle|İşlem başarısız. Bağlantıyı ve tekrarları kontrol edip listeyi yeniden açın."
        "zh" -> "书签|添加书签|编辑|操作失败。请检查链接和重复项，然后重新打开列表。"
        else -> "Bookmarks|Add bookmark|Edit|Action failed. Check the link and duplicates, then reopen the list."
    }.split('|')
    val title = words[0]
    val add = words[1]
    val edit = words[2]
    val error = words[3]
}

internal fun eligiblePageLink(value: String): Boolean {
    val normalized = canonical(value) ?: return false
    return normalized == value || normalized == "$value/"
}
