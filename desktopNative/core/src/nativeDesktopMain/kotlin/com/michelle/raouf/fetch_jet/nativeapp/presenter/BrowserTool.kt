package com.michelle.raouf.fetch_jet.nativeapp.presenter

// A status only. There is no approved browser package or installer action.
internal fun browserToolNotice(locale: String): String = when (locale.substringBefore('-').substringBefore('_')) {
    "ar" -> "أداة اختيارية. لا تتوفر حزمة متصفح موثّقة حاليًا. لن يبدأ أي تنزيل تلقائي."
    "de" -> "Optionales Werkzeug. Kein geprüftes Browserpaket verfügbar. Kein automatischer Download."
    "es" -> "Herramienta opcional. No hay un paquete de navegador verificado. No se descarga nada automáticamente."
    "fa" -> "ابزار اختیاری است. بستهٔ تأییدشدهٔ مرورگر موجود نیست. دانلود خودکار انجام نمی‌شود."
    "fr" -> "Outil facultatif. Aucun navigateur vérifié disponible. Aucun téléchargement automatique."
    "hi" -> "वैकल्पिक टूल। सत्यापित ब्राउज़र पैकेज उपलब्ध नहीं है। अपने आप कोई डाउनलोड नहीं होगा।"
    "id" -> "Alat opsional. Paket peramban terverifikasi belum tersedia. Tidak ada unduhan otomatis."
    "it" -> "Strumento facoltativo. Nessun pacchetto browser verificato disponibile. Nessun download automatico."
    "ja" -> "オプション機能です。検証済みのブラウザパッケージはありません。自動ダウンロードは行いません。"
    "ko" -> "선택적 도구입니다. 검증된 브라우저 패키지가 없습니다. 자동으로 다운로드하지 않습니다."
    "pt" -> "Ferramenta opcional. Nenhum pacote de navegador verificado disponível. Sem download automático."
    "ru" -> "Дополнительный инструмент. Проверенного пакета браузера пока нет. Автозагрузка не выполняется."
    "tr" -> "İsteğe bağlı araç. Doğrulanmış tarayıcı paketi yok. Otomatik indirme yapılmaz."
    "zh" -> "可选工具。暂无经过验证的浏览器安装包，不会自动下载。"
    else -> "Optional tool. No verified browser package is available. Nothing downloads automatically."
}
