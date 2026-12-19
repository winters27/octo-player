package app.winters.octo.ui.imports

import app.winters.octo.subsonic.ImportServiceLink
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.security.MessageDigest

// The heads-up sheet's steps and the import words come from the Octo server's per-language docs
// (docs/import-guide{,.ru}.json, docs/import-words{,.ru}.json), copied byte for byte into
// fixtures/ and pinned by the server's sha256. The catalog holds the same words, so the sheet
// reads the same in the apps as on the Family web page.
class ImportGuideTest {
    private val pins = mapOf(
        "import-guide.json" to "9286e9f8c0b4bbf1fda96db153ff991c6e169a00abc157118f0b1e54afe50a02",
        "import-guide.ru.json" to "685181b9be70866770337119f1d96547765b19402a844bba01c96b3e3fca3749",
        "import-words.json" to "95b4eee06f25fc695f59b942f6513dff278e495a5e671427c232af441483762f",
        "import-words.ru.json" to "914b3d2ecaf35d400a968da7d2d4937ed813eb497f3a8143bef76fc0b21c8ead",
    )

    private val yandex = ImportServiceLink("yandex-music", "Yandex Music", "https://www.tunemymusic.com/transfer/yandex-to-file", "Yandex")

    @Test
    fun theFixturesAreTheServersDocs() {
        for ((name, sha) in pins) {
            val bytes = repoFile("fixtures/$name").readBytes()
            assertEquals(name, sha, sha256(bytes))
            assertEquals("$name.sha256", sha, repoFile("fixtures/$name.sha256").readText().trim())
        }
    }

    @Test
    fun theCatalogHoldsTheDocsWordsInBothLanguages() {
        for ((lang, suffix) in listOf("en" to "", "ru" to ".ru")) {
            val catalog = json(repoFile("fixtures/i18n/$lang.json"))
            for (name in listOf("import-guide", "import-words")) {
                val docs = json(repoFile("fixtures/$name$suffix.json"))
                for ((key, value) in docs.getValue("strings").jsonObject) {
                    assertEquals("$lang $key", value.jsonPrimitive.content, catalog.getValue("strings").jsonObject.getValue(key).jsonPrimitive.content)
                }
                for ((key, forms) in docs.getValue("plurals").jsonObject) {
                    assertEquals("$lang $key", forms, catalog.getValue("plurals").jsonObject.getValue(key))
                }
            }
        }
    }

    @Test
    fun theSheetNamesTheServiceAndItsTile() {
        val guide = importGuide(yandex, GuidePlatform.Android)
        assertEquals("Bring your Yandex Music", guide.title)
        assertEquals(
            listOf(
                "Tap Let’s Start, then pick Yandex.",
                "Sign in to Yandex Music, then choose the playlists and liked songs to bring.",
                "Pick Export to file, choose CSV, then tap Export.",
                "Save the file, then come back to Octo.",
            ),
            guide.steps,
        )
        assertEquals("Back in Octo, tap Use the file I just downloaded. It opens your Downloads.", guide.back)
        assertEquals("Open TuneMyMusic", guide.open)
        assertEquals("Not now", guide.notNow)
        assertEquals(
            "Back in Octo, tap Use the file I just downloaded, or drop the file on this page.",
            importGuide(yandex, GuidePlatform.Desktop).back,
        )
        assertEquals("Tap Let’s Start, then pick Yandex Music.", importGuide(yandex.copy(tile = " "), GuidePlatform.Android).steps.first())
    }

    private fun json(file: File): JsonObject = Json.parseToJsonElement(file.readText()).jsonObject

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

fun repoFile(path: String): File =
    generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, path) }
        .firstOrNull(File::isFile)
        ?: error("$path not found above ${File("").absolutePath}")
