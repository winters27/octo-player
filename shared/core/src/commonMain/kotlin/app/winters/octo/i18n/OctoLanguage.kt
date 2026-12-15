package app.winters.octo.i18n

import kotlinx.serialization.Serializable
import kotlin.math.abs

// Persisted app language choice. Unknown or corrupted values degrade to System.
@Serializable
enum class AppLanguage(val code: String) {
    System("system"),
    En("en"),
    Ru("ru"),
    ;

    fun resolve(systemLanguageTag: String? = defaultSystemLanguageTag()): OctoLocale = when (this) {
        System -> OctoLocale.resolve(systemLanguageTag)
        En -> OctoLocale.En
        Ru -> OctoLocale.Ru
    }

    companion object {
        fun fromCode(raw: String?): AppLanguage {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.code == clean } ?: System
        }

        fun defaultSystemLanguageTag(): String? = runCatching {
            java.util.Locale.getDefault()?.toLanguageTag()
        }.getOrNull()
    }
}

// Concrete UI locale backed by a canonical JSON string catalog.
enum class OctoLocale(val code: String, val nativeName: String) {
    En("en", "English"),
    Ru("ru", "Русский"),
    ;

    companion object {
        fun resolve(systemLanguageTag: String?): OctoLocale {
            val tag = systemLanguageTag?.trim()?.lowercase().orEmpty()
            if (tag == "ru" || tag.startsWith("ru-") || tag.startsWith("ru_")) {
                return Ru
            }
            return En
        }
    }
}

// CLDR cardinal plural categories used across English and Russian catalogs.
enum class PluralCategory(val key: String) {
    One("one"),
    Few("few"),
    Many("many"),
    Other("other"),
}

// Exact CLDR cardinal plural selection for supported locales.
fun pluralCategory(locale: OctoLocale, count: Long): PluralCategory {
    val n = abs(count)
    return when (locale) {
        OctoLocale.En -> if (n == 1L) PluralCategory.One else PluralCategory.Other
        OctoLocale.Ru -> {
            val mod10 = n % 10L
            val mod100 = n % 100L
            when {
                mod10 == 1L && mod100 != 11L -> PluralCategory.One
                mod10 in 2L..4L && mod100 !in 12L..14L -> PluralCategory.Few
                else -> PluralCategory.Many
            }
        }
    }
}

fun pluralCategory(locale: OctoLocale, count: Int): PluralCategory = pluralCategory(locale, count.toLong())
