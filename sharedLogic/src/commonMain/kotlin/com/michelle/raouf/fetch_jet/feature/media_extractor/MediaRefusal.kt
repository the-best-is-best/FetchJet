package com.michelle.raouf.fetch_jet.feature.media_extractor

object MediaRefusal {
    private val refusedText = Regex(
        "will not be supported|primarily used for piracy|is no longer supported since|known to use DRM",
        RegexOption.IGNORE_CASE
    )

    @kotlin.concurrent.Volatile
    private var lastNoted: String? = null

    fun errorSaysRefused(text: String?): Boolean = text != null && refusedText.containsMatchIn(text)

    fun note(text: String?) {
        lastNoted = text
    }

    fun clear() {
        lastNoted = null
    }

    fun lastError(): String? = lastNoted
}
