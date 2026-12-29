package com.michelle.raouf.fetch_jet.core.network

class BrowserSiteLabels(locale: String) {
    private val words = when (locale.take(2).lowercase()) {
        "ar" -> "أذونات الموقع|الكاميرا|الميكروفون|الموقع التقريبي|افتح صفحة HTTPS أولًا.|طلب إذن للتطبيق فقط|السماح لهذه الصفحة|مسموح لهذه الصفحة|إلغاء كل أذونات الصفحة|غير متاح|رفض النظام الإذن. راجع الإعدادات.|أعد المحاولة على الموقع بعد السماح. ينتهي الإذن عند مغادرة الصفحة أو التطبيق. بعد الاستخدام، يؤدي ذلك أو الإلغاء إلى إغلاق الصفحة. تبقى بيانات الموقع وأذونات النظام.|انتهى إذن الصفحة."
        "de" -> "Websiteberechtigungen|Kamera|Mikrofon|Ungefährer Standort|Öffne zuerst eine HTTPS-Seite.|Nur App-Zugriff anfragen|Für diese Seite erlauben|Für diese Seite erlaubt|Alle Seitenrechte entziehen|Nicht verfügbar|Vom System abgelehnt. Einstellungen prüfen.|Nach der Freigabe auf der Seite erneut versuchen. Beim Verlassen der Seite oder App endet der Zugriff. Nach Nutzung schließt sich die Seite dann oder beim Widerruf. Websitedaten und Systemrechte bleiben.|Seitenzugriff beendet."
        "es" -> "Permisos del sitio|Cámara|Micrófono|Ubicación aproximada|Abre primero una página HTTPS.|Pedir permiso solo para la app|Permitir en esta página|Permitido en esta página|Revocar todos los permisos de la página|No disponible|El sistema denegó el acceso. Revisa los ajustes.|Tras permitir, vuelve a intentarlo en el sitio. El acceso termina al salir de la página o la app. Si se usó, la página se cierra al salir o revocar. Se conservan los datos y permisos del sistema.|El permiso de la página ha caducado."
        "fa" -> "مجوزهای سایت|دوربین|میکروفون|مکان تقریبی|ابتدا صفحه‌ای با HTTPS باز کنید.|درخواست مجوز فقط برای برنامه|اجازه برای این صفحه|برای این صفحه مجاز است|لغو همهٔ مجوزهای صفحه|در دسترس نیست|سیستم اجازه نداد. تنظیمات را بررسی کنید.|پس از دادن اجازه دوباره در سایت تلاش کنید. با خروج از صفحه یا برنامه مجوز پایان می‌یابد. پس از استفاده، با خروج یا لغو مجوز صفحه بسته می‌شود. داده‌های سایت و مجوزهای سیستم باقی می‌مانند.|مجوز صفحه پایان یافت."
        "fr" -> "Autorisations du site|Caméra|Microphone|Position approximative|Ouvrez d’abord une page HTTPS.|Demander pour l’app uniquement|Autoriser pour cette page|Autorisé pour cette page|Révoquer tous les accès de la page|Indisponible|Refus du système. Vérifiez les réglages.|Après autorisation, réessayez sur le site. Quitter la page ou l’app met fin à l’accès. Après utilisation, la page se ferme à la sortie ou à la révocation. Données du site et droits système conservés.|Accès de la page terminé."
        "hi" -> "साइट की अनुमतियाँ|कैमरा|माइक्रोफ़ोन|अनुमानित स्थान|पहले HTTPS पेज खोलें।|सिर्फ़ ऐप के लिए अनुमति माँगें|इस पेज को अनुमति दें|इस पेज को अनुमति है|पेज की सभी अनुमतियाँ हटाएँ|उपलब्ध नहीं|सिस्टम ने मना किया। सेटिंग देखें।|अनुमति देने के बाद साइट पर फिर कोशिश करें। पेज या ऐप छोड़ने पर अनुमति खत्म होगी। इस्तेमाल के बाद छोड़ने या अनुमति हटाने पर पेज बंद होगा। साइट डेटा और सिस्टम अनुमतियाँ रहेंगी।|पेज की अनुमति खत्म हुई।"
        "id" -> "Izin situs|Kamera|Mikrofon|Perkiraan lokasi|Buka halaman HTTPS dahulu.|Minta izin aplikasi saja|Izinkan untuk halaman ini|Diizinkan untuk halaman ini|Cabut semua izin halaman|Tidak tersedia|Sistem menolak. Periksa pengaturan.|Coba lagi di situs setelah memberi izin. Izin berakhir saat meninggalkan halaman atau aplikasi. Setelah digunakan, halaman ditutup saat keluar atau izin dicabut. Data situs dan izin sistem tetap ada.|Izin halaman berakhir."
        "it" -> "Autorizzazioni del sito|Fotocamera|Microfono|Posizione approssimativa|Prima apri una pagina HTTPS.|Chiedi solo per l’app|Consenti per questa pagina|Consentito per questa pagina|Revoca tutti i permessi della pagina|Non disponibile|Accesso negato dal sistema. Verifica le impostazioni.|Dopo il consenso riprova sul sito. Uscendo dalla pagina o dall’app termina l’accesso. Dopo l’uso, la pagina si chiude all’uscita o alla revoca. I dati del sito e i permessi di sistema restano.|Accesso della pagina terminato."
        "ja" -> "サイトの権限|カメラ|マイク|おおよその位置情報|まず HTTPS ページを開いてください。|アプリの権限のみをリクエスト|このページで許可|このページで許可済み|ページの権限をすべて取り消す|利用できません|システムが拒否しました。設定を確認してください。|許可後にサイトで再試行してください。ページやアプリを離れると権限が切れます。使用後は離れるか取り消すとページが閉じます。サイトデータとシステムの権限は残ります。|ページの権限が切れました。"
        "ko" -> "사이트 권한|카메라|마이크|대략적인 위치|먼저 HTTPS 페이지를 여세요.|앱 권한만 요청|이 페이지에 허용|이 페이지에 허용됨|페이지 권한 모두 취소|사용할 수 없음|시스템에서 거부했습니다. 설정을 확인하세요.|허용한 뒤 사이트에서 다시 시도하세요. 페이지나 앱을 나가면 권한이 만료됩니다. 사용 후 나가거나 취소하면 페이지가 닫힙니다. 사이트 데이터와 시스템 권한은 유지됩니다.|페이지 권한이 만료되었습니다."
        "pt" -> "Permissões do site|Câmara|Microfone|Localização aproximada|Abra primeiro uma página HTTPS.|Pedir apenas para a aplicação|Permitir nesta página|Permitido nesta página|Revogar todas as permissões da página|Indisponível|O sistema recusou. Verifique as definições.|Após permitir, tente de novo no site. Ao sair da página ou da aplicação, o acesso termina. Após o uso, sair ou revogar fecha a página. Os dados do site e as permissões do sistema mantêm-se.|Permissão da página expirada."
        "ru" -> "Разрешения сайта|Камера|Микрофон|Примерное местоположение|Сначала откройте страницу HTTPS.|Запросить только для приложения|Разрешить этой странице|Разрешено этой странице|Отозвать все разрешения страницы|Недоступно|Система отказала. Проверьте настройки.|После разрешения повторите действие на сайте. При выходе со страницы или из приложения доступ прекращается. После использования выход или отзыв закрывает страницу. Данные сайта и системные разрешения сохраняются.|Доступ страницы прекращён."
        "tr" -> "Site izinleri|Kamera|Mikrofon|Yaklaşık konum|Önce bir HTTPS sayfası açın.|Yalnızca uygulama için izin iste|Bu sayfaya izin ver|Bu sayfaya izin verildi|Tüm sayfa izinlerini kaldır|Kullanılamıyor|Sistem reddetti. Ayarları kontrol edin.|İzin verdikten sonra sitede tekrar deneyin. Sayfadan veya uygulamadan ayrılınca izin biter. Kullanımdan sonra ayrılmak veya izni kaldırmak sayfayı kapatır. Site verileri ve sistem izinleri korunur.|Sayfanın izni sona erdi."
        "zh" -> "网站权限|摄像头|麦克风|大致位置|请先打开 HTTPS 页面。|仅申请应用权限|允许此页面使用|已允许此页面使用|撤销此页面的所有权限|不可用|系统已拒绝，请检查设置。|授权后请在网站上重试。离开页面或应用后权限即失效。使用后离开或撤销权限会关闭页面。网站数据和系统权限会保留。|页面权限已失效。"
        else -> "Site permissions|Camera|Microphone|Approximate location|Open an HTTPS page first.|Request app permission only|Allow for this page|Allowed for this page|Revoke all page permissions|Unavailable|System denied access. Check settings.|After allowing, retry on the site. Access ends when you leave the page or app. Once used, leaving or revoking closes the page. Site data and system permissions stay.|Page access ended."
    }.split('|')

    val title = words[0]
    val camera = words[1]
    val microphone = words[2]
    val location = words[3]
    val secure = words[4]
    val request = words[5]
    val allow = words[6]
    val allowed = words[7]
    val revoke = words[8]
    val unavailable = words[9]
    val denied = words[10]
    val summary = words[11]
    val ended = words[12]

    fun label(capability: BrowserCapability) = when (capability) {
        BrowserCapability.CAMERA -> camera
        BrowserCapability.MICROPHONE -> microphone
        BrowserCapability.LOCATION -> location
    }
}
