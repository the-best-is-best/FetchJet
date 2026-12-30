package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.core.edition.AppFeatures
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.queue_manager.DetectLinkTypeUseCase
import kotlinx.serialization.json.*
import com.michelle.raouf.fetch_jet.feature.http_downloader.httpResourceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow

class BrowserMediaRow internal constructor(
    val index: Int, val format: String, val source: String, val location: String, val details: String
)

private data class MediaEntry(val frame: String, val framePage: String, val player: Int, val url: String, val format: String,
                              val bytes: Long?, val height: Int?)
private data class MediaScan(val entries: List<MediaEntry>, val incomplete: Boolean)

private fun webLink(raw: String): String? {
    if (raw.length !in 1..8192 || raw.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
    val url = validatedBridgeAudioUrl(raw)?.substringBefore('#') ?: return null
    val authority = url.substringAfter("://").substringBefore('/').substringBefore('?')
    if ('%' in authority || authority.isBlank() || authority.endsWith(':')) return null
    if (url.any { it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' || it in "<>\"'`" }) return null
    return url
}

private val frameId = Regex("""0(?:\.\d{1,3}){0,5}""")
private val part = Regex("""(?:^|/)(?:seg(?:ment)?|chunk|frag(?:ment)?|part|init)[-_]?\d*(?:[-_.]|/|$)|/range/|[?&](?:range|bytestart|byteend|bytes)=|\.(?:ts|m4s|cmfv|cmfa|m4f|aac|vtt)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
private val direct = setOf("mp4","webm","mov","mkv","m4v","avi","mp3","m4a","opus","ogg","flac","wav","pdf","zip","7z","bin")
private val hls = setOf("application/vnd.apple.mpegurl","application/x-mpegurl","audio/mpegurl","audio/x-mpegurl")

private fun classify(url: String, mime: String): String? {
    val path = url.substringBefore('?').substringAfter("://").substringAfter('/', "")
    val ext = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
    if (part.containsMatchIn("/" + url.substringAfter("://").substringAfter('/', "")) ||
        mime == "video/mp2t" || "iso.segment" in mime || ext == "torrent") return null
    val byMime = when (mime) {
        in hls -> "HLS"
        "application/dash+xml" -> "DASH"
        else -> null
    }
    val byPath = when (ext) {
        "m3u8" -> "HLS"
        "mpd" -> "DASH"
        else -> null
    }
    if (byMime != null && byMime != byPath && (byPath != null || ext in direct)) return null
    return byMime ?: byPath ?: when {
        ext in direct -> ext.uppercase()
        mime in setOf("video/mp4","video/webm","audio/mp4","audio/mpeg","audio/ogg","audio/webm") -> mime
        else -> null
    }
}

private fun parseScan(page: String, raw: String): MediaScan? {
    if (raw.length > 262144 || webLink(page) == null) return null
    val parsed = Json.parseToJsonElement(raw)
    val data = if (parsed is JsonPrimitive && parsed.isString) Json.parseToJsonElement(parsed.content) else parsed
    val obj = data.jsonObject
    if (obj["page"] != JsonPrimitive(page)) return null
    val input = obj.getValue("items").jsonArray
    if (input.size > 96) return null
    val result = linkedMapOf<Triple<String, Int, String>, MediaEntry>()
    var incomplete = obj["incomplete"] == JsonPrimitive(true)
    for (item in input) {
        val row = item.jsonObject
        val frame = row.getValue("frame").jsonPrimitive.content
        val framePage = row.getValue("framePage").jsonPrimitive.content
        if (webLink(framePage) == null) return null
        if (CapturedHeaders.originOf(page) != CapturedHeaders.originOf(framePage) ||
            (frame == "0" && framePage != page)) return null
        val player = row.getValue("player").jsonPrimitive.int
        if (!frameId.matches(frame) || player !in 1..96) return null
        val url = webLink(row.getValue("url").jsonPrimitive.content)
        val mime = row["mime"]?.jsonPrimitive?.content.orEmpty().substringBefore(';').trim().lowercase()
        val format = url?.let { classify(it, mime) }
        if (url == null || format == null || url == webLink(framePage) ||
            (page.startsWith("https:", true) && url.startsWith("http:", true))) {
            incomplete = true
            continue
        }
        val key = Triple(frame, player, url)
        val old = result[key]
        if (old != null && (old.format != format || old.framePage != framePage)) return null
        val bytes = row["bytes"]?.jsonPrimitive?.longOrNull?.takeIf { it in 1..9007199254740991L }
        val height = row["height"]?.jsonPrimitive?.intOrNull?.takeIf { it in 1..16384 }
        result[key] = MediaEntry(frame, framePage, player, url, format, old?.bytes ?: bytes, old?.height ?: height)
    }
    return MediaScan(result.values.toList(), incomplete)
}

class BrowserMediaPicker private constructor(
    private val page: String,
    private val scan: MediaScan?,
    locale: String,
    private val attachmentName: String?
) {
    constructor(page: String, raw: String, locale: String) :
        this(page, runCatching { parseScan(page, raw) }.getOrNull(), locale, null)

    companion object {
        fun attachment(page: String, url: String, name: String, locale: String): BrowserMediaPicker {
            val target = webLink(url)
            val allowed = webLink(page) != null && target != null &&
                !(page.startsWith("https:", true) && target.startsWith("http:", true))
            val entry = if (allowed && target != null)
                MediaEntry("0", page, 1, target, classify(target, "") ?: "HTTP", null, null) else null
            val safeName = name.takeIf { it.length <= 255 && it != "." && it != ".." &&
                it.none { c -> c == '/' || c == '\\' || c.isISOControl() } }.orEmpty()
            return BrowserMediaPicker(page, MediaScan(listOfNotNull(entry), entry == null), locale, safeName)
        }
    }

    val attachment = attachmentName != null
    private val entries = scan?.entries.orEmpty()
    private val consumed = MutableStateFlow(false)
    private val session = BrowserRecapture.active()
    val replacing = session?.inApp == true
    val rows = entries.mapIndexed { i, entry ->
        val path = entry.url.substringBefore('?')
        val origin = path.substringBefore("://") + "://" + path.substringAfter("://").substringBefore('/')
        val name = path.removePrefix(origin).takeLast(120)
        val details = listOfNotNull(entry.height?.let { "${it}p" }, entry.bytes?.let { "$it B" }).joinToString(" · ")
        BrowserMediaRow(i, entry.format, "\u2066$origin · $name\u2069", "#${i+1} · ${entry.frame} / ${entry.player}", details)
    }
    val warning = browserMediaWarning(locale)
    val incomplete = entries.isEmpty() || scan?.incomplete != false

    private fun validate(index: Int, currentPage: String, fresh: String): String? {
        if (consumed.value || page != currentPage || scan == null) return null
        val selected = entries.getOrNull(index) ?: return null
        if (attachment) return selected.url
        val now = runCatching { parseScan(currentPage, fresh) }.getOrNull() ?: return null
        if (now != scan) return null
        val manifest = selected.format == "HLS" || selected.format == "DASH"
        if (manifest && !AppFeatures.mediaExtractor) return null
        val engine = DetectLinkTypeUseCase()(selected.url)
        if (engine != (if (manifest) EngineType.MEDIA_STREAM else EngineType.HTTP_DIRECT)) return null
        return selected.url
    }

    fun submit(index: Int, currentPage: String, fresh: String): Boolean {
        return requestReview(validate(index, currentPage, fresh) ?: return false)
    }

    suspend fun replace(index: Int, currentPage: String, fresh: String): Boolean {
        val armed = session?.takeIf { it.inApp && BrowserRecapture.active() === it } ?: return false
        val url = validate(index, currentPage, fresh) ?: return false
        val key = httpResourceKey(armed.originalUrl)
        if (key.isBlank() || key != httpResourceKey(url) || url == armed.originalUrl) return false
        if (!consumed.compareAndSet(false, true)) return false
        return withContext(Dispatchers.IO) {
            if (BrowserRecapture.active() !== armed) false else armed.accept(armed, url)
        }
    }

    fun cancelReplacement() {
        session?.takeIf { it.inApp }?.let { BrowserRecapture.claim(it) }
    }

    fun submitPage(currentPage: String): Boolean {
        if (attachment || page != currentPage || scan == null) return false
        return requestReview(webLink(currentPage) ?: return false)
    }

    private fun requestReview(url: String): Boolean {
        if (session != null || BrowserRecapture.active() != null || BrowserRecapture.blocksUnboundRequest(url)) return false
        val handler = ExternalDownloadBridge.onExternalRequest ?: return false
        if (!consumed.compareAndSet(false, true)) return false
        handler(ExternalDownloadRequest(url = url, review = true, browserPage = page, fileName = attachmentName.orEmpty()))
        return true
    }
}

object BrowserMedia {
    val script = """
(function () {
  var out = {page:location.href,items:[],incomplete:false}, frames = 0, budget = 96000;
  function scan(w, path, depth) {
    if (depth > 5 || ++frames > 24) { out.incomplete = true; return; }
    try {
      var framePage=w.location.href, d = w.document, nodes = d.querySelectorAll('video,audio,a[download]');
      if (!/^https?:/i.test(framePage)) { out.incomplete=true; return; }
      if (nodes.length > 96) out.incomplete = true;
      for (var i=0; i<Math.min(nodes.length,96); i++) {
        var el=nodes[i], sources=el.querySelectorAll('source[src]');
        if (el.srcObject) { out.incomplete=true; continue; }
        var current=el.currentSrc || el.src || el.href || '';
        function add(url,mime,height) {
          if (!url || url.length>8192 || out.items.length>=96 || (budget-=url.length+framePage.length)<0) { out.incomplete=true; return; }
          var size=0;
          try {
            var records=w.performance.getEntriesByName(url,'resource');
            var r=records.length===1 && records[0];
            if (r && r.responseStatus===200 && r.encodedBodySize>0 && r.encodedBodySize===r.decodedBodySize)
              size=r.encodedBodySize;
          } catch (_) {}
          out.items.push({frame:path,framePage:framePage,player:i+1,url:url,mime:(mime||'').slice(0,100),bytes:size,height:height||0});
        }
        if (current && !/^https?:/i.test(current)) { out.incomplete=true; continue; }
        if (current) add(current,el.type,el.videoHeight);
        if (!current && !sources.length) out.incomplete=true;
        if (sources.length>32) out.incomplete=true;
        for (var j=0;j<Math.min(sources.length,32);j++) {
          var s=sources[j];
          add(s.src,s.type,s.src===current ? el.videoHeight : 0);
        }
      }
      try {
        var resEntries = w.performance && w.performance.getEntriesByType ? w.performance.getEntriesByType('resource') : [];
        var seen = {};
        for (var q = 0; q < out.items.length; q++) seen[out.items[q].url] = true;
        for (var rIdx = 0; rIdx < resEntries.length && out.items.length < 96; rIdx++) {
          var ru = resEntries[rIdx] && resEntries[rIdx].name || '';
          if (!/^https?:/i.test(ru) || ru.length > 8192 || seen[ru]) continue;
          if (!/\.(m3u8|mpd)(?:[?#]|$)/i.test(ru)) continue;
          seen[ru] = true;
          if ((budget -= ru.length + framePage.length) < 0) { out.incomplete = true; break; }
          out.items.push({frame:path,framePage:framePage,player:1,url:ru,mime:'',bytes:0,height:0});
        }
      } catch (_) {}
      if (w.frames.length>24) out.incomplete=true;
      for (var k=0;k<Math.min(w.frames.length,24);k++) scan(w.frames[k],path+'.'+(k+1),depth+1);
    } catch (_) { out.incomplete=true; }
  }
  scan(window,'0',0);
  return JSON.stringify(out);
})()
""".trimIndent()
}

private fun browserMediaWarning(locale: String) = when (locale.take(2)) {
    "ar" -> "تعذّر تأكيد بعض المصادر أو روابط blob. حدّث القائمة واختر مصدرًا واضحًا."
    "de" -> "Quelle oder Blob-Link nicht eindeutig. Liste aktualisieren und Quelle wählen."
    "es" -> "Hay fuentes o enlaces blob sin confirmar. Actualiza la lista y elige una fuente."
    "fa" -> "برخی منابع یا پیوندهای blob تأیید نشدند. فهرست را تازه و منبع را انتخاب کنید."
    "fr" -> "Source ou lien blob non vérifié. Actualisez la liste et choisissez une source."
    "hi" -> "कुछ स्रोत या blob लिंक सत्यापित नहीं हैं। सूची रीफ़्रेश करके स्रोत चुनें।"
    "id" -> "Sumber atau tautan blob belum pasti. Muat ulang daftar dan pilih sumber."
    "it" -> "Alcune fonti o URL blob non sono verificati. Aggiorna l’elenco e scegli una fonte."
    "ja" -> "一部のソースや blob リンクを確認できません。一覧を更新し、ソースを選択してください。"
    "ko" -> "일부 소스 또는 blob 링크를 확인할 수 없습니다. 목록을 새로 고치고 소스를 선택하세요."
    "pt" -> "Algumas fontes ou URLs blob não foram verificadas. Atualize a lista e escolha a fonte."
    "ru" -> "Источник или ссылка blob не подтверждены. Обновите список и выберите источник."
    "tr" -> "Bazı kaynaklar veya blob bağlantıları doğrulanamadı. Listeyi yenileyip kaynak seçin."
    "zh" -> "部分来源或 blob 链接无法确认。请刷新列表并选择明确的来源。"
    else -> "Some sources or blob links cannot be verified. Refresh the list and choose a source."
}
