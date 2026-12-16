package app.winters.octo.i18n

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OctoI18nTest {
    private val placeholderRegex = Regex("""\{[a-zA-Z0-9_]+\}|%[0-9$]*[dsf]""")
    private val forbiddenDashes = listOf('\u2014', '\u2013')

    @After
    fun restoreEnglish() {
        OctoStrings.setLocale(OctoLocale.En)
    }

    private fun repoFixturesDir(): File {
        var dir: File? = File(System.getProperty("user.dir")).canonicalFile
        while (dir != null) {
            val candidate = File(dir, "fixtures/i18n")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        error("fixtures/i18n not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun bundledCatalogsMatchCanonicalFixturesByteForByte() {
        val fixtures = repoFixturesDir()
        for (locale in OctoLocale.entries) {
            val canonical = File(fixtures, "${locale.code}.json").readBytes()
            val bundled = OctoStrings::class.java.getResourceAsStream("${locale.code}.json")!!.use { it.readBytes() }
            assertFalse("${locale.code}.json must not contain CR bytes", canonical.contains('\r'.code.toByte()))
            assertEquals("${locale.code}.json matches fixtures/i18n", canonical.decodeToString(), bundled.decodeToString())
        }
    }

    @Test
    fun englishAndRussianCatalogsHaveCompleteKeyAndPlaceholderParity() {
        val en = OctoStrings.forLocale(OctoLocale.En)
        val ru = OctoStrings.forLocale(OctoLocale.Ru)

        assertTrue("en catalog has strings", en.stringKeys.isNotEmpty())
        assertTrue("en catalog has plurals", en.pluralKeys.isNotEmpty())
        assertEquals("string keys match between en and ru", en.stringKeys, ru.stringKeys)
        assertEquals("plural keys match between en and ru", en.pluralKeys, ru.pluralKeys)

        for (key in en.stringKeys) {
            val enVal = requireNotNull(en.rawString(key))
            val ruVal = requireNotNull(ru.rawString(key))
            assertTrue("en string $key non-blank", enVal.isNotBlank())
            assertTrue("ru string $key non-blank", ruVal.isNotBlank())
            assertEquals("placeholders match for $key", placeholders(enVal), placeholders(ruVal))
            for (dash in forbiddenDashes) {
                assertFalse("en $key has forbidden dash", dash in enVal)
                assertFalse("ru $key has forbidden dash", dash in ruVal)
            }
        }

        for (key in en.pluralKeys) {
            val enForms = requireNotNull(en.rawPlurals(key))
            val ruForms = requireNotNull(ru.rawPlurals(key))
            val expectedPlaceholders = placeholders(requireNotNull(enForms["other"]))
            for (form in listOf("one", "other")) {
                val value = requireNotNull(enForms[form]) { "en missing $key.$form" }
                assertTrue("en $key.$form non-blank", value.isNotBlank())
                assertEquals("en $key.$form placeholders", expectedPlaceholders, placeholders(value))
                for (dash in forbiddenDashes) assertFalse("en $key.$form has dash", dash in value)
            }
            for (form in listOf("one", "few", "many", "other")) {
                val value = requireNotNull(ruForms[form]) { "ru missing $key.$form" }
                assertTrue("ru $key.$form non-blank", value.isNotBlank())
                assertEquals("ru $key.$form placeholders", expectedPlaceholders, placeholders(value))
                for (dash in forbiddenDashes) assertFalse("ru $key.$form has dash", dash in value)
            }
        }
    }

    @Test
    fun russianConnectNamesSitAtTheStartAfterAColonOrInGuillemets() {
        val ru = OctoStrings.forLocale(OctoLocale.Ru)
        val values = ru.stringKeys.filter { it.startsWith("connect.") }.map { it to requireNotNull(ru.rawString(it)) } +
            ru.pluralKeys.filter { it.startsWith("connect.") }.flatMap { key ->
                requireNotNull(ru.rawPlurals(key)).map { (form, value) -> "plurals.$key.$form" to value }
            }
        assertTrue("the rule reads the Connect words", values.size > 60)
        val failing = values.filter { (_, value) -> !russianNamesPlaced(value) }
        assertEquals("names in Russian Connect words", emptyList<Pair<String, String>>(), failing)
    }

    @Test
    fun theRussianNameRuleCatchesEachWayANameCanBreakTheSentence() {
        assertTrue(russianNamesPlaced("{device}: без звука"))
        assertTrue(russianNamesPlaced("Играет: {device}"))
        assertTrue(russianNamesPlaced("Эта музыка уже на устройстве «{device}». Готово."))
        assertTrue(russianNamesPlaced("{song} · с {place}"))
        assertFalse("after a preposition", russianNamesPlaced("Играет на {device}"))
        assertFalse("the subject of a past-tense verb", russianNamesPlaced("Устройство {from} не в сети."))
        assertFalse("half quoted", russianNamesPlaced("на устройстве «{device} сейчас"))
        assertFalse("straight quotes", russianNamesPlaced("Выберите \"Управлять\""))
        assertFalse("curly quotes", russianNamesPlaced("Выберите “Управлять”"))
        assertFalse("yo", russianNamesPlaced("Попробуйте ещё раз."))
    }

    private val namePlaceholder = Regex("""\{(device|from|name|owner|person)\}""")

    private fun russianNamesPlaced(value: String): Boolean {
        if (listOf('"', '“', '”', 'ё', 'Ё').any { it in value }) return false
        return namePlaceholder.findAll(value).all { match ->
            val before = value.substring(0, match.range.first)
            val after = value.substring(match.range.last + 1)
            before.isEmpty() || before.endsWith(": ") || (before.endsWith("«") && after.startsWith("»"))
        }
    }

    @Test
    fun russianFourFormPluralizationMatchesCldr() {
        val ru = OctoStrings.forLocale(OctoLocale.Ru)
        val expected = mapOf(
            0 to "0 песен",
            1 to "1 песня",
            2 to "2 песни",
            3 to "3 песни",
            4 to "4 песни",
            5 to "5 песен",
            10 to "10 песен",
            11 to "11 песен",
            12 to "12 песен",
            14 to "14 песен",
            21 to "21 песня",
            22 to "22 песни",
            24 to "24 песни",
            25 to "25 песен",
            101 to "101 песня",
            111 to "111 песен",
            112 to "112 песен",
            1000 to "1000 песен",
        )
        for ((count, text) in expected) {
            assertEquals("count=$count", text, ru.plural("count.songs", count))
        }
        assertEquals("-1 песня", ru.plural("count.songs", -1))
        assertEquals("1 song", OctoStrings.forLocale(OctoLocale.En).plural("count.songs", 1))
        assertEquals("0 songs", OctoStrings.forLocale(OctoLocale.En).plural("count.songs", 0))
        assertEquals("2 songs", OctoStrings.forLocale(OctoLocale.En).plural("count.songs", 2))
    }

    @Test
    fun languageParsingAndLocaleResolutionFallbackSafely() {
        assertEquals(AppLanguage.System, AppLanguage.fromCode(null))
        assertEquals(AppLanguage.System, AppLanguage.fromCode(""))
        assertEquals(AppLanguage.System, AppLanguage.fromCode("xx"))
        assertEquals(AppLanguage.System, AppLanguage.fromCode("system"))
        assertEquals(AppLanguage.En, AppLanguage.fromCode("EN"))
        assertEquals(AppLanguage.Ru, AppLanguage.fromCode(" ru "))

        for (tag in listOf("ru", "ru-RU", "ru_RU", "ru-KZ", "RU-by")) {
            assertEquals(tag, OctoLocale.Ru, OctoLocale.resolve(tag))
        }
        for (tag in listOf(null, "", "en", "en-US", "de-DE", "fr_FR")) {
            assertEquals(tag.toString(), OctoLocale.En, OctoLocale.resolve(tag))
        }
    }

    @Test
    fun aStoredOrSystemRussianShowsEnglishWhileOnlyEnglishIsOffered() {
        assertEquals(setOf(OctoLocale.En), OFFERED_LOCALES)
        assertFalse(LANGUAGE_CHOICE_OFFERED)
        assertEquals(OctoLocale.En, AppLanguage.Ru.resolve("en-US"))
        assertEquals(OctoLocale.En, AppLanguage.System.resolve("ru-RU"))
        assertEquals(OctoLocale.En, OctoStrings.setLanguage(AppLanguage.Ru, "ru-RU"))
        assertEquals("Home", OctoStrings.t("nav.home"))

        val both = OctoLocale.entries.toSet()
        assertEquals(OctoLocale.Ru, AppLanguage.Ru.resolve("en-US", offered = both))
        assertEquals(OctoLocale.Ru, AppLanguage.System.resolve("ru-RU", offered = both))
    }

    @Test
    fun reactiveSwitchAndSafeTemplateFormatting() {
        OctoStrings.setLocale(OctoLocale.En)
        assertEquals("Home", OctoStrings.t("nav.home"))
        assertEquals("System (English)", OctoStrings.current.choiceLabel(AppLanguage.System, OctoLocale.En))
        assertEquals("Русский", OctoStrings.current.choiceLabel(AppLanguage.Ru, OctoLocale.En))

        OctoStrings.setLocale(OctoLocale.Ru)
        assertEquals("Главная", OctoStrings.t("nav.home"))
        assertEquals("Как в системе (Русский)", OctoStrings.current.choiceLabel(AppLanguage.System, OctoLocale.Ru))
        assertEquals("English", OctoStrings.current.choiceLabel(AppLanguage.En, OctoLocale.Ru))

        // Extra or missing params never crash.
        assertEquals("Диск 2", OctoStrings.t("album.disc", "number" to 2, "extra" to "ignored"))
        assertEquals("Диск {number}", OctoStrings.t("album.disc"))
        assertEquals("unknown.key", OctoStrings.t("unknown.key"))

        // Single-pass token scanner prevents chained expansion when a value contains "{other}".
        assertEquals(
            "Днем: {dark}. Ночью: Светлая.",
            OctoStrings.t("theme.match_help", "light" to "{dark}", "dark" to "Светлая"),
        )

        // Long.MIN_VALUE pluralization never overflows signed abs().
        assertEquals(PluralCategory.Many, pluralCategory(OctoLocale.Ru, Long.MIN_VALUE))
        assertEquals(PluralCategory.Other, pluralCategory(OctoLocale.En, Long.MIN_VALUE))

        // Locale-aware thousands grouping uses NBSP in Russian and comma in English.
        assertEquals("1\u00A0234 песни", OctoStrings.forLocale(OctoLocale.Ru).pluralGrouped("count.songs", 1_234))
        assertEquals("1,234 songs", OctoStrings.forLocale(OctoLocale.En).pluralGrouped("count.songs", 1_234))
    }

    private fun placeholders(text: String): List<String> =
        placeholderRegex.findAll(text).map { it.value }.sorted().toList()
}
