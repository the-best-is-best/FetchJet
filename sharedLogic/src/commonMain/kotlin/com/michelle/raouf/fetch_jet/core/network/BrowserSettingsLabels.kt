package com.michelle.raouf.fetch_jet.core.network

class BrowserSettingsLabels(locale: String) {
    private val words = when (locale.take(2).lowercase()) {
        "ar" -> "إعدادات المتصفح|محرك البحث|فتح صفحة البحث في علامات التبويب الجديدة|التكبير|الخصوصية|حظر النوافذ المنبثقة حتى عند النقر|السماح بالنوافذ عند النقر هنا|استعادة علامات التبويب وسجلها|إغلاق كل علامات التبويب ومسح سجلها|ستبقى الإشارات المرجعية وملفات تعريف الارتباط وإعدادات المواقع.|عرض المرفقات للمراجعة|السماح بملفات تعريف الارتباط للجهات الخارجية|حظر بعض الإعلانات وأدوات التتبع|الطلبات المحظورة في هذا العرض|تعذر الحفظ. حاول مرة أخرى.|إيقاف حجب الإعلانات على هذا الموقع فقط (حتى تغادره)"
        "de" -> "Browsereinstellungen|Suchmaschine|Suchseite in neuen Tabs öffnen|Zoom|Datenschutz|Auch angetippte Pop-ups sperren|Angetippte Pop-ups hier erlauben|Tabs und Verlauf wiederherstellen|Alle Tabs schließen und Verlauf löschen|Lesezeichen, Cookies und Website-Einstellungen bleiben erhalten.|Anhänge zur Prüfung anzeigen|Drittanbieter-Cookies zulassen|Einige Anzeigen und Tracker blockieren|In dieser Ansicht blockierte Anfragen|Speichern fehlgeschlagen. Erneut versuchen.|Werbeblocker nur auf dieser Website ausschalten (bis du sie verlässt)"
        "es" -> "Ajustes del navegador|Buscador|Abrir el buscador en pestañas nuevas|Zoom|Privacidad|Bloquear ventanas emergentes incluso al tocar|Permitirlas aquí al tocar|Restaurar pestañas e historial|Cerrar todas las pestañas y borrar su historial|Se conservan los marcadores, las cookies y los ajustes de sitios.|Mostrar adjuntos para revisión|Permitir cookies de terceros|Bloquear algunos anuncios y rastreadores|Solicitudes bloqueadas en esta vista|No se pudo guardar. Inténtalo de nuevo.|Desactivar el bloqueo de anuncios solo en este sitio (hasta que lo dejes)"
        "fa" -> "تنظیمات مرورگر|موتور جستجو|باز کردن صفحهٔ جستجو در برگه‌های جدید|بزرگ‌نمایی|حریم خصوصی|مسدود کردن پنجره‌های بازشو حتی با لمس|اجازهٔ باز شدن با لمس در این سایت|بازیابی برگه‌ها و تاریخچه|بستن همهٔ برگه‌ها و پاک کردن تاریخچهٔ آن‌ها|نشانک‌ها، کوکی‌ها و تنظیمات سایت باقی می‌مانند.|نمایش پیوست‌ها برای بررسی|اجازهٔ کوکی‌های شخص ثالث|مسدود کردن برخی تبلیغات و ردیاب‌ها|درخواست‌های مسدودشده در این نما|ذخیره نشد. دوباره تلاش کنید.|خاموش کردن مسدودسازی تبلیغات فقط در این سایت (تا وقتی از آن خارج شوید)"
        "fr" -> "Paramètres du navigateur|Moteur de recherche|Ouvrir le moteur dans les nouveaux onglets|Zoom|Confidentialité|Bloquer les fenêtres même après un appui|Les autoriser ici après un appui|Restaurer les onglets et leur historique|Fermer tous les onglets et effacer leur historique|Les favoris, les cookies et les réglages des sites sont conservés.|Afficher les pièces jointes pour vérification|Autoriser les cookies tiers|Bloquer certaines publicités et certains traqueurs|Requêtes bloquées dans cette vue|Échec de l’enregistrement. Réessayez.|Désactiver le blocage des pubs sur ce site uniquement (jusqu'à le quitter)"
        "hi" -> "ब्राउज़र सेटिंग|खोज इंजन|नए टैब में खोज पेज खोलें|ज़ूम|निजता|टैप करने पर भी पॉप-अप रोकें|यहाँ टैप करने पर पॉप-अप खोलें|टैब और इतिहास वापस लाएँ|सभी टैब बंद करके उनका इतिहास मिटाएँ|बुकमार्क, कुकी और साइट सेटिंग बनी रहेंगी।|समीक्षा के लिए अटैचमेंट दिखाएँ|तीसरे पक्ष की कुकी की अनुमति दें|कुछ विज्ञापन और ट्रैकर रोकें|इस दृश्य में रोके गए अनुरोध|सेव नहीं हुआ। फिर कोशिश करें।|केवल इस साइट पर विज्ञापन ब्लॉकिंग बंद करें (साइट छोड़ने तक)"
        "id" -> "Setelan peramban|Mesin telusur|Buka halaman pencarian di tab baru|Zoom|Privasi|Blokir pop-up meski diketuk|Izinkan pop-up yang diketuk di sini|Pulihkan tab dan riwayat|Tutup semua tab dan hapus riwayatnya|Markah, cookie, dan setelan situs tetap ada.|Tampilkan lampiran untuk ditinjau|Izinkan cookie pihak ketiga|Blokir sebagian iklan dan pelacak|Permintaan diblokir di tampilan ini|Gagal menyimpan. Coba lagi.|Matikan pemblokiran iklan hanya di situs ini (sampai Anda meninggalkannya)"
        "it" -> "Impostazioni browser|Motore di ricerca|Apri la ricerca nelle nuove schede|Zoom|Privacy|Blocca i popup anche al tocco|Consenti qui i popup al tocco|Ripristina schede e cronologia|Chiudi tutte le schede e cancella la cronologia|Preferiti, cookie e impostazioni dei siti restano salvati.|Mostra gli allegati per la verifica|Consenti cookie di terze parti|Blocca alcuni annunci e traccianti|Richieste bloccate in questa vista|Salvataggio non riuscito. Riprova.|Disattiva il blocco degli annunci solo su questo sito (finché non lo lasci)"
        "ja" -> "ブラウザ設定|検索エンジン|新しいタブで検索ページを開く|ズーム|プライバシー|タップしたポップアップもブロック|ここではタップ時に許可|タブと履歴を復元|すべてのタブを閉じて履歴を消去|ブックマーク、Cookie、サイト設定は残ります。|添付ファイルの確認画面を表示|サードパーティ Cookie を許可|一部の広告とトラッカーをブロック|この画面でブロックしたリクエスト|保存できません。もう一度お試しください。|このサイトだけで広告ブロックをオフにする（離れるまで）"
        "ko" -> "브라우저 설정|검색 엔진|새 탭에서 검색 페이지 열기|확대/축소|개인정보 보호|탭한 팝업도 차단|여기서 탭한 팝업 허용|탭 및 방문 기록 복원|모든 탭 닫고 방문 기록 삭제|북마크, 쿠키 및 사이트 설정은 유지됩니다.|첨부 파일 확인 화면 표시|서드 파티 쿠키 허용|일부 광고 및 추적기 차단|이 화면에서 차단한 요청|저장하지 못했습니다. 다시 시도하세요.|이 사이트에서만 광고 차단 끄기(사이트를 떠날 때까지)"
        "pt" -> "Definições do navegador|Motor de pesquisa|Abrir pesquisa nos novos separadores|Zoom|Privacidade|Bloquear pop-ups mesmo ao tocar|Permitir pop-ups ao tocar aqui|Restaurar separadores e histórico|Fechar todos os separadores e limpar o histórico|Os favoritos, cookies e definições dos sites serão mantidos.|Mostrar anexos para revisão|Permitir cookies de terceiros|Bloquear alguns anúncios e rastreadores|Pedidos bloqueados nesta vista|Não foi possível guardar. Tente novamente.|Desativar o bloqueio de anúncios só neste site (até você sair)"
        "ru" -> "Настройки браузера|Поисковая система|Открывать поиск в новых вкладках|Масштаб|Конфиденциальность|Блокировать окна даже при нажатии|Разрешать окна по нажатию здесь|Восстанавливать вкладки и историю|Закрыть все вкладки и очистить их историю|Закладки, файлы cookie и настройки сайтов сохранятся.|Показывать вложения для проверки|Разрешить сторонние cookie|Блокировать часть рекламы и трекеров|Запросов заблокировано в этом окне|Не удалось сохранить. Повторите попытку.|Отключить блокировку рекламы только на этом сайте (до ухода с него)"
        "tr" -> "Tarayıcı ayarları|Arama motoru|Yeni sekmelerde arama sayfasını aç|Yakınlaştırma|Gizlilik|Dokunulan açılır pencereleri de engelle|Burada dokununca izin ver|Sekmeleri ve geçmişi geri yükle|Tüm sekmeleri kapat ve geçmişlerini sil|Yer imleri, çerezler ve site ayarları korunur.|Ekleri incelemek için göster|Üçüncü taraf çerezlerine izin ver|Bazı reklamları ve izleyicileri engelle|Bu görünümde engellenen istekler|Kaydedilemedi. Tekrar deneyin.|Reklam engellemeyi yalnızca bu sitede kapat (siteden ayrılana kadar)"
        "zh" -> "浏览器设置|搜索引擎|在新标签页打开搜索主页|缩放|隐私|拦截弹窗，包括点击打开的弹窗|允许在此处点击打开弹窗|恢复标签页和历史记录|关闭所有标签页并清除其历史记录|书签、Cookie 和网站设置将保留。|显示附件以供确认|允许第三方 Cookie|拦截部分广告和跟踪器|此视图中拦截的请求|无法保存，请重试。|仅在此网站关闭广告拦截（离开后恢复）"
        else -> "Browser settings|Search engine|Open search home in new tabs|Zoom|Privacy|Block pop-ups even when tapped|Allow tapped pop-ups here|Restore tabs and history|Close all tabs and clear their history|Bookmarks, cookies and site settings will stay.|Show attachments for review|Allow third-party cookies|Block some ads and trackers|Requests blocked in this view|Couldn’t save. Try again.|Turn off ad blocking on this site only (until you leave it)"
    }.split('|')
    val permissions = BrowserSiteLabels(locale)
    val privateUnavailable = PrivateBrowserLabels(locale).unavailable
    val title = words[0]
    val search = words[1]
    val home = words[2]
    val zoom = words[3]
    val privacy = words[4]
    val popups = words[5]
    val exception = words[6]
    val restore = words[7]
    val clearTabs = words[8]
    val kept = words[9]
    val attachments = words[10]
    val cookies = words[11]
    val filter = words[12]
    val blocked = words[13]
    val failure = words[14]
    val bypass = words[15]
}
