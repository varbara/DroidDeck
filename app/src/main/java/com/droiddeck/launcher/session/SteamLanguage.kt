package com.droiddeck.launcher.session

import java.util.Locale

object SteamLanguage {
    const val DEFAULT = "english"

    val all: Set<String> = setOf(
        "arabic", "bulgarian", "schinese", "tchinese", "czech", "danish", "dutch", "english",
        "finnish", "french", "german", "greek", "hungarian", "indonesian", "italian", "japanese",
        "koreana", "norwegian", "polish", "portuguese", "brazilian", "romanian", "russian",
        "spanish", "latam", "swedish", "thai", "turkish", "ukrainian", "vietnamese", "malay",
    )

    val options: List<Pair<String, String>> = listOf(
        "thai" to "ไทย (Thai)",
        "english" to "English",
        "japanese" to "日本語 (Japanese)",
        "schinese" to "简体中文 (Simplified Chinese)",
        "tchinese" to "繁體中文 (Traditional Chinese)",
        "koreana" to "한국어 (Korean)",
        "arabic" to "العربية (Arabic)",
        "bulgarian" to "Български (Bulgarian)",
        "czech" to "Čeština (Czech)",
        "danish" to "Dansk (Danish)",
        "dutch" to "Nederlands (Dutch)",
        "finnish" to "Suomi (Finnish)",
        "french" to "Français (French)",
        "german" to "Deutsch (German)",
        "greek" to "Ελληνικά (Greek)",
        "hungarian" to "Magyar (Hungarian)",
        "indonesian" to "Bahasa Indonesia (Indonesian)",
        "italian" to "Italiano (Italian)",
        "norwegian" to "Norsk (Norwegian)",
        "polish" to "Polski (Polish)",
        "portuguese" to "Português (Portuguese)",
        "brazilian" to "Português do Brasil (Brazilian Portuguese)",
        "romanian" to "Română (Romanian)",
        "russian" to "Русский (Russian)",
        "spanish" to "Español (Spanish)",
        "latam" to "Español latinoamericano (Latin American Spanish)",
        "swedish" to "Svenska (Swedish)",
        "turkish" to "Türkçe (Turkish)",
        "ukrainian" to "Українська (Ukrainian)",
        "vietnamese" to "Tiếng Việt (Vietnamese)",
        "malay" to "Bahasa Melayu (Malay)",
    )

    fun label(code: String): String = options.firstOrNull { it.first == code }?.second ?: code

    private val latinAmerica = setOf(
        "419", "AR", "BO", "CL", "CO", "CR", "CU", "DO", "EC", "GT", "HN", "MX", "NI", "PA", "PE",
        "PR", "PY", "SV", "US", "UY", "VE",
    )

    fun forLocale(locale: Locale, region: String? = null): String {
        val country = locale.country.ifEmpty { region.orEmpty() }
        return when (locale.language) {
            "ar" -> "arabic"
            "bg" -> "bulgarian"
            "cs" -> "czech"
            "da" -> "danish"
            "nl" -> "dutch"
            "en" -> "english"
            "fi" -> "finnish"
            "fr" -> "french"
            "de" -> "german"
            "el" -> "greek"
            "hu" -> "hungarian"
            "id", "in" -> "indonesian"
            "it" -> "italian"
            "ms" -> "malay"
            "ja" -> "japanese"
            "ko" -> "koreana"
            "nb", "no", "nn" -> "norwegian"
            "pl" -> "polish"
            "pt" -> if (country == "BR") "brazilian" else "portuguese"
            "ro" -> "romanian"
            "ru" -> "russian"
            "es" -> if (country in latinAmerica) "latam" else "spanish"
            "sv" -> "swedish"
            "th" -> "thai"
            "tr" -> "turkish"
            "uk" -> "ukrainian"
            "vi" -> "vietnamese"
            "zh" -> when {
                locale.script == "Hant" -> "tchinese"
                locale.script == "Hans" -> "schinese"
                country == "TW" || country == "HK" || country == "MO" -> "tchinese"
                else -> "schinese"
            }
            else -> DEFAULT
        }
    }
}
