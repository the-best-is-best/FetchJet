package com.michelle.raouf.fetch_jet.core.network

class BrowserPageLink internal constructor(val url: String, private val valid: () -> Boolean) {
    private var used = false

    fun consume(liveUrl: String): String? {
        if (used) return null
        used = true
        return url.takeIf { valid() && liveUrl == it }
    }
}

class PageLinkLabels(locale: String) {
    private val words = when (locale.take(2).lowercase()) {
        "ar" -> "مشاركة الرابط|فتح خارج التطبيق|الرابط غير متاح. افتح صفحة عامة بدون بيانات دخول أو معلمات إضافية."
        "de" -> "Link teilen|Extern öffnen|Link nicht verfügbar. Öffne eine öffentliche Seite ohne Anmeldedaten oder Parameter."
        "es" -> "Compartir enlace|Abrir fuera de la aplicación|Enlace no disponible. Abre una página pública sin credenciales ni parámetros."
        "fa" -> "اشتراک‌گذاری پیوند|باز کردن خارج از برنامه|پیوند در دسترس نیست. صفحه‌ای عمومی بدون اطلاعات ورود یا پارامتر باز کنید."
        "fr" -> "Partager le lien|Ouvrir hors de l’application|Lien indisponible. Ouvrez une page publique sans identifiants ni paramètres."
        "hi" -> "लिंक शेयर करें|ऐप के बाहर खोलें|लिंक उपलब्ध नहीं है। बिना लॉगिन जानकारी या पैरामीटर वाला सार्वजनिक पेज खोलें।"
        "id" -> "Bagikan tautan|Buka di luar aplikasi|Tautan tidak tersedia. Buka halaman publik tanpa kredensial atau parameter."
        "it" -> "Condividi link|Apri fuori dall’app|Link non disponibile. Apri una pagina pubblica senza credenziali o parametri."
        "ja" -> "リンクを共有|アプリ外で開く|リンクを利用できません。認証情報やパラメータのない公開ページを開いてください。"
        "ko" -> "링크 공유|앱 외부에서 열기|링크를 사용할 수 없습니다. 로그인 정보나 매개변수가 없는 공개 페이지를 여세요."
        "pt" -> "Compartilhar link|Abrir fora do app|Link indisponível. Abra uma página pública sem credenciais ou parâmetros."
        "ru" -> "Поделиться ссылкой|Открыть вне приложения|Ссылка недоступна. Откройте общедоступную страницу без учётных данных и параметров."
        "tr" -> "Bağlantıyı paylaş|Uygulama dışında aç|Bağlantı kullanılamıyor. Kimlik bilgisi veya parametre içermeyen herkese açık bir sayfa açın."
        "zh" -> "分享链接|在应用外打开|链接不可用。请打开不含登录信息或参数的公开页面。"
        else -> "Share link|Open outside the app|Link unavailable. Open a public page without credentials or parameters."
    }.split('|')
    val share = words[0]
    val external = words[1]
    val unavailable = words[2]
}
