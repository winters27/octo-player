package app.winters.octo.i18n

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.winters.octo.subsonic.RequestLanguage
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

@Serializable
private data class CatalogJson(
    val strings: Map<String, String> = emptyMap(),
    val plurals: Map<String, Map<String, String>> = emptyMap(),
)

// Immutable locale string catalog with safe English fallback and placeholder formatting.
class OctoCatalog internal constructor(
    val locale: OctoLocale,
    private val strings: Map<String, String>,
    private val plurals: Map<String, Map<String, String>>,
    private val fallback: OctoCatalog?,
) {
    val stringKeys: Set<String> get() = strings.keys
    val pluralKeys: Set<String> get() = plurals.keys

    fun rawString(key: String): String? = strings[key]

    fun rawPlurals(key: String): Map<String, String>? = plurals[key]

    operator fun get(key: String, vararg args: Pair<String, Any?>): String {
        val template = strings[key] ?: fallback?.strings?.get(key) ?: key
        return formatTemplate(template, args)
    }

    fun plural(key: String, count: Long, vararg args: Pair<String, Any?>): String {
        val category = pluralCategory(locale, count)
        val forms = plurals[key]
        val template = forms?.get(category.key)
            ?: forms?.get(PluralCategory.Other.key)
            ?: fallback?.let { fb ->
                val fbCat = pluralCategory(fb.locale, count)
                fb.plurals[key]?.get(fbCat.key) ?: fb.plurals[key]?.get(PluralCategory.Other.key)
            }
            ?: key
        val merged = buildList(args.size + 1) {
            add("count" to count)
            for (arg in args) add(arg)
        }.toTypedArray()
        return formatTemplate(template, merged)
    }

    fun plural(key: String, count: Int, vararg args: Pair<String, Any?>): String =
        plural(key, count.toLong(), *args)

    fun pluralGrouped(key: String, count: Long, vararg args: Pair<String, Any?>): String {
        val category = pluralCategory(locale, count)
        val forms = plurals[key]
        val template = forms?.get(category.key)
            ?: forms?.get(PluralCategory.Other.key)
            ?: fallback?.let { fb ->
                val fbCat = pluralCategory(fb.locale, count)
                fb.plurals[key]?.get(fbCat.key) ?: fb.plurals[key]?.get(PluralCategory.Other.key)
            }
            ?: key
        val merged = buildList(args.size + 1) {
            add("count" to formatGroupedNumber(count, locale))
            for (arg in args) add(arg)
        }.toTypedArray()
        return formatTemplate(template, merged)
    }

    fun pluralGrouped(key: String, count: Int, vararg args: Pair<String, Any?>): String =
        pluralGrouped(key, count.toLong(), *args)

    // Localized label for the "System (English)" / "Система (Русский)" option.
    fun systemOptionLabel(resolvedSystemLocale: OctoLocale): String =
        get("lang.system_with_locale", "language" to resolvedSystemLocale.nativeName)

    // Native endonym for explicit languages, localized System option for System.
    fun choiceLabel(language: AppLanguage, resolvedSystemLocale: OctoLocale): String = when (language) {
        AppLanguage.System -> systemOptionLabel(resolvedSystemLocale)
        AppLanguage.En -> OctoLocale.En.nativeName
        AppLanguage.Ru -> OctoLocale.Ru.nativeName
    }

    // Single-pass token scanner so parameter values containing "{other}" never re-expand.
    private fun formatTemplate(template: String, args: Array<out Pair<String, Any?>>): String {
        if (args.isEmpty() || '{' !in template) return template
        val lookup = HashMap<String, String>(args.size * 2)
        for ((name, value) in args) {
            lookup[name] = value?.toString().orEmpty()
        }
        val out = StringBuilder(template.length + 16)
        var i = 0
        while (i < template.length) {
            val ch = template[i]
            if (ch == '{') {
                val close = template.indexOf('}', i + 1)
                if (close > i + 1) {
                    val key = template.substring(i + 1, close)
                    val replacement = lookup[key]
                    if (replacement != null) {
                        out.append(replacement)
                        i = close + 1
                        continue
                    }
                }
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }
}

// Reactive and thread-safe localization hub shared by Android and Desktop.
object OctoStrings {
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = ConcurrentHashMap<OctoLocale, OctoCatalog>()

    @Volatile
    private var atomicLocale: OctoLocale = OctoLocale.En

    // Compose snapshot state so reading OctoStrings.current or OctoStrings.t inside
    // any @Composable recomposes instantaneously on language switches.
    var activeLocale by mutableStateOf(OctoLocale.En)
        private set

    val currentLocale: OctoLocale
        get() = activeLocale

    val current: OctoCatalog
        get() = forLocale(activeLocale)

    fun setLocale(locale: OctoLocale) {
        atomicLocale = locale
        RequestLanguage.code = locale.code
        if (activeLocale != locale) {
            activeLocale = locale
        }
    }

    fun setLanguage(language: AppLanguage, systemLanguageTag: String? = AppLanguage.defaultSystemLanguageTag()): OctoLocale {
        val resolved = language.resolve(systemLanguageTag)
        setLocale(resolved)
        return resolved
    }

    fun forLocale(locale: OctoLocale): OctoCatalog {
        cache[locale]?.let { return it }
        val english = if (locale == OctoLocale.En) null else forLocale(OctoLocale.En)
        val parsed = loadCatalogJson(locale)
        val built = OctoCatalog(locale, parsed.strings, parsed.plurals, english)
        return cache.putIfAbsent(locale, built) ?: built
    }

    fun t(key: String, vararg args: Pair<String, Any?>): String = current.get(key, *args)

    fun p(key: String, count: Long, vararg args: Pair<String, Any?>): String = current.plural(key, count, *args)

    fun p(key: String, count: Int, vararg args: Pair<String, Any?>): String = current.plural(key, count.toLong(), *args)

    fun pGrouped(key: String, count: Int, vararg args: Pair<String, Any?>): String = current.pluralGrouped(key, count.toLong(), *args)

    // Non-snapshot fast read for background threads / non-Compose callers.
    fun currentNonReactive(): OctoCatalog = forLocale(atomicLocale)

    private fun loadCatalogJson(locale: OctoLocale): CatalogJson {
        val name = "${locale.code}.json"
        val stream = OctoStrings::class.java.getResourceAsStream(name)
            ?: OctoStrings::class.java.classLoader?.getResourceAsStream("app/winters/octo/i18n/$name")
            ?: error("Missing i18n catalog resource: $name")
        val text = stream.use { it.readBytes().toString(Charsets.UTF_8) }
        return json.decodeFromString(CatalogJson.serializer(), text)
    }
}

val LocalOctoStrings = compositionLocalOf<OctoCatalog> { OctoStrings.current }
