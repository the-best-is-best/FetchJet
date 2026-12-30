package com.michelle.raouf.fetch_jet.core.i18n.start

data class CountryEntry(
    val code: String,
    val name: String,
    val languageCodes: List<String>
)

data class LocaleDescriptor(
    val code: String,
    val autonym: String,
    val englishName: String,
    val baseFallback: String? = null,
    val rtl: Boolean = false,
    val enabled: Boolean = true
)

object LanguageCatalog {
    val allDescriptors: List<LocaleDescriptor> = listOf(
        LocaleDescriptor("en", "English", "English"),
        LocaleDescriptor("ar", "العربية", "Arabic", rtl = true),
        LocaleDescriptor("fr", "Français", "French", baseFallback = "en"),
        LocaleDescriptor("de", "Deutsch", "German", baseFallback = "en"),
        LocaleDescriptor("es", "Español", "Spanish", baseFallback = "en"),
        LocaleDescriptor("pt", "Português", "Portuguese", baseFallback = "en"),
        LocaleDescriptor("it", "Italiano", "Italian", baseFallback = "en"),
        LocaleDescriptor("ru", "Русский", "Russian", baseFallback = "en"),
        LocaleDescriptor("tr", "Türkçe", "Turkish", baseFallback = "en"),
        LocaleDescriptor("id", "Bahasa Indonesia", "Indonesian", baseFallback = "en"),
        LocaleDescriptor("zh", "简体中文", "Chinese (Simplified)", baseFallback = "en"),
        LocaleDescriptor("ja", "日本語", "Japanese", baseFallback = "en"),
        LocaleDescriptor("ko", "한국어", "Korean", baseFallback = "en"),
        LocaleDescriptor("hi", "हिन्दी", "Hindi", baseFallback = "en"),
        LocaleDescriptor("fa", "فارسی", "Persian", baseFallback = "en", rtl = true),
        LocaleDescriptor("ms", "Bahasa Melayu", "Malay", baseFallback = "en", enabled = false),
        LocaleDescriptor("ta", "தமிழ்", "Tamil", baseFallback = "en", enabled = false),
        LocaleDescriptor("bn", "বাংলা", "Bengali", baseFallback = "en", enabled = false),
        LocaleDescriptor("mr", "मराठी", "Marathi", baseFallback = "hi", enabled = false),
        LocaleDescriptor("te", "తెలుగు", "Telugu", baseFallback = "en", enabled = false),
        LocaleDescriptor("gu", "ગુજરાતી", "Gujarati", baseFallback = "en", enabled = false),
        LocaleDescriptor("ur", "اردو", "Urdu", baseFallback = "ar", rtl = true, enabled = false),
        LocaleDescriptor("arz-EG", "مصري", "Egyptian Arabic", baseFallback = "ar", rtl = true, enabled = false),
        LocaleDescriptor("apc-LB", "لبناني", "Lebanese Arabic", baseFallback = "ar", rtl = true, enabled = false)
    )

    val countries: List<CountryEntry> = listOf(
        CountryEntry("BR", "Brazil", listOf("pt")),
        CountryEntry("CN", "China", listOf("zh")),
        CountryEntry("DE", "Germany", listOf("de")),
        CountryEntry("EG", "Egypt", listOf("ar", "arz-EG", "en")),
        CountryEntry("ES", "Spain", listOf("es")),
        CountryEntry("FR", "France", listOf("fr")),
        CountryEntry("GB", "United Kingdom", listOf("en")),
        CountryEntry("ID", "Indonesia", listOf("id")),
        CountryEntry("IN", "India", listOf("hi", "en", "bn", "mr", "te", "ta", "gu", "ur")),
        CountryEntry("IR", "Iran", listOf("fa")),
        CountryEntry("IT", "Italy", listOf("it")),
        CountryEntry("JP", "Japan", listOf("ja")),
        CountryEntry("KR", "South Korea", listOf("ko")),
        CountryEntry("LB", "Lebanon", listOf("ar", "apc-LB", "fr", "en")),
        CountryEntry("MX", "Mexico", listOf("es")),
        CountryEntry("MY", "Malaysia", listOf("ms", "en", "zh", "ta")),
        CountryEntry("PK", "Pakistan", listOf("ur", "en")),
        CountryEntry("PT", "Portugal", listOf("pt")),
        CountryEntry("RU", "Russia", listOf("ru")),
        CountryEntry("SA", "Saudi Arabia", listOf("ar", "en")),
        CountryEntry("SG", "Singapore", listOf("en", "zh", "ms", "ta")),
        CountryEntry("TR", "Turkey", listOf("tr")),
        CountryEntry("AE", "United Arab Emirates", listOf("ar", "en")),
        CountryEntry("US", "United States", listOf("en", "es"))
    ).sortedBy { it.name }

    private val dialectFallbacks = mapOf(
        "arz" to "ar",
        "apc" to "ar"
    )

    private val enabledCodes: Set<String>
        get() = appLanguages.mapTo(mutableSetOf()) { it.localeCode.lowercase() }

    fun enabledLocales(): List<LocaleDescriptor> {
        val enabled = enabledCodes
        return allDescriptors.filter { it.enabled && it.code.lowercase() in enabled }
    }

    fun plannedLocales(): List<LocaleDescriptor> =
        allDescriptors.filterNot { it.enabled }

    fun descriptorFor(code: String): LocaleDescriptor? =
        allDescriptors.firstOrNull { it.code.equals(code, ignoreCase = true) }

    fun countriesWithEnabledLanguages(): List<CountryEntry> {
        val enabled = enabledCodes
        return countries.mapNotNull { country ->
            val available = country.languageCodes.filter { it.lowercase() in enabled }
            if (available.isEmpty()) null else country.copy(languageCodes = available)
        }
    }

    fun enabledLanguagesForCountry(countryCode: String): List<LocaleDescriptor> {
        val enabled = enabledCodes
        val country = countries.firstOrNull { it.code.equals(countryCode, ignoreCase = true) } ?: return emptyList()
        return country.languageCodes
            .filter { it.lowercase() in enabled }
            .mapNotNull { descriptorFor(it) }
    }

    fun searchCountries(query: String): List<CountryEntry> {
        val q = query.trim().lowercase()
        val list = countriesWithEnabledLanguages()
        if (q.isEmpty()) return list
        return list.filter { country ->
            country.name.lowercase().contains(q) ||
                country.code.lowercase().contains(q) ||
                country.languageCodes.any { code ->
                    val desc = descriptorFor(code)
                    code.lowercase().contains(q) ||
                        desc?.autonym?.lowercase()?.contains(q) == true ||
                        desc?.englishName?.lowercase()?.contains(q) == true
                }
        }
    }

    fun searchEnabledLocales(query: String): List<LocaleDescriptor> {
        val q = query.trim().lowercase()
        val list = enabledLocales()
        if (q.isEmpty()) return list
        return list.filter { desc ->
            desc.code.lowercase().contains(q) ||
                desc.autonym.lowercase().contains(q) ||
                desc.englishName.lowercase().contains(q)
        }
    }

    fun resolveSupportedLocale(rawTag: String): String? {
        val normalized = rawTag.trim().replace('_', '-').lowercase()
        if (normalized.isEmpty()) return null
        val enabled = enabledCodes
        if (normalized in enabled) return appLanguages.first { it.localeCode.equals(normalized, ignoreCase = true) }.localeCode
        val base = normalized.substringBefore('-')
        if (base in enabled) return appLanguages.first { it.localeCode.equals(base, ignoreCase = true) }.localeCode
        val mapped = dialectFallbacks[base] ?: descriptorFor(normalized)?.baseFallback ?: descriptorFor(base)?.baseFallback
        if (mapped != null && mapped.lowercase() in enabled) {
            return appLanguages.first { it.localeCode.equals(mapped, ignoreCase = true) }.localeCode
        }
        return null
    }
}
