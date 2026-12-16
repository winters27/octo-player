// Bring your music on the real desktop page against a pretend Octo server: every service tile
// draws its brand mark, a tile opens the heads-up sheet and nothing leaves the app, Open
// TuneMyMusic opens the export page exactly as the server sent it and waits for the file, Not now
// goes back with nothing opened, the waiting card brings the steps back, and the page is titled
// Bring your music.
package app.winters.octo.desktop.pages

import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.nav.Visit
import app.winters.octo.desktop.search.commandsFor
import app.winters.octo.ui.imports.BRING_YOUR_MUSIC
import app.winters.octo.ui.imports.IMPORT_SERVICE_IDS
import app.winters.octo.ui.imports.ImportStep
import app.winters.octo.ui.imports.SHOW_THE_STEPS
import app.winters.octo.ui.imports.brandMark
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BringMusicDesktopTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = FakeServer()
    private val apple = "https://www.tunemymusic.com/transfer/apple-music-to-file?utm_source=octo&lang=en"

    @After
    fun stop() = server.close()

    private fun page(): PageScene {
        server.answer(
            "getOpenSubsonicExtensions",
            """"openSubsonicExtensions":[{"name":"octoImports","versions":[1,2,3]}]""",
            type = "octo",
        )
        server.answer(
            "getImportServices",
            """"importServices":{"services":[${IMPORT_SERVICE_IDS.joinToString(",") { id ->
                val url = if (id == "apple-music") apple else "https://www.tunemymusic.com/transfer/$id-to-file"
                """{"id":"$id","name":"${id.replace('-', ' ')}","exportUrl":"$url","tile":"$id"}"""
            }}]}""",
            type = "octo",
        )
        server.answer("getImports", """"imports":{"lists":[],"trickle":{"state":"idle","perHour":20}}""", type = "octo")
        val scene = PageScene(folder.root, server, listOf("octoImports:1", "octoImports:2", "octoImports:3"))
        scene.show { app -> ImportPage(app, Visit(0, Page.Imports, null)) }
        scene.waitFor("the tiles show") { scene.tagged("service-apple-music") != null }
        return scene
    }

    @Test
    fun everyTileDrawsItsBrandMark() = page().use { scene ->
        for (id in IMPORT_SERVICE_IDS) {
            assertNotNull("$id has a tile", scene.tagged("service-$id"))
            if (brandMark(id) != null) assertNotNull("$id draws its mark", scene.tagged("mark-$id"))
        }
        assertTrue("the page is Bring your music", scene.has("Bring your music"))
    }

    @Test
    fun theSearchBoxOpensItAsBringYourMusicAndStillAnswersImport() = page().use { scene ->
        val command = commandsFor(scene.app).single { it.title == BRING_YOUR_MUSIC }
        assertTrue(command.words.contains("import"))
        assertTrue(command.words.contains("yandex"))
    }

    @Test
    fun aTileOpensTheHeadsUpAndNothingLeavesTheApp() = page().use { scene ->
        scene.pressTag("service-apple-music")
        scene.waitFor("the heads-up sheet opens") { scene.tagged(HEADS_UP_OPEN_TAG) != null }
        assertTrue("nothing opened yet", scene.opened.isEmpty())
        assertNotNull("the sheet shows the service's mark", scene.tagged(HEADS_UP_MARK_TAG))
        for (index in 0 until 4) assertNotNull("step ${index + 1}", scene.tagged("$HEADS_UP_STEP_TAG-$index"))
        assertTrue(scene.app.imports.step is ImportStep.HeadsUp)
    }

    @Test
    fun openTuneMyMusicOpensTheExportPageExactlyAsSent() = page().use { scene ->
        scene.pressTag("service-apple-music")
        scene.waitFor("the heads-up sheet opens") { scene.tagged(HEADS_UP_OPEN_TAG) != null }
        scene.pressTag(HEADS_UP_OPEN_TAG)
        scene.waitFor("the sheet closes") { scene.tagged(HEADS_UP_OPEN_TAG) == null }
        assertEquals(listOf(apple), scene.opened)
        assertEquals("apple-music", (scene.app.imports.step as ImportStep.Waiting).service?.id)
    }

    @Test
    fun notNowGoesBackWithNothingOpened() = page().use { scene ->
        scene.pressTag("service-apple-music")
        scene.waitFor("the heads-up sheet opens") { scene.tagged(HEADS_UP_NOT_NOW_TAG) != null }
        scene.pressTag(HEADS_UP_NOT_NOW_TAG)
        scene.waitFor("the sheet closes") { scene.tagged(HEADS_UP_NOT_NOW_TAG) == null }
        assertTrue(scene.opened.isEmpty())
        assertEquals(ImportStep.Choose, scene.app.imports.step)
    }

    @Test
    fun closingTheSheetAnyOtherWayGoesBackToo() = page().use { scene ->
        scene.pressTag("service-apple-music")
        scene.waitFor("the heads-up sheet opens") { scene.tagged(HEADS_UP_OPEN_TAG) != null }
        scene.app.popups.close()
        scene.settle()
        assertEquals(ImportStep.Choose, scene.app.imports.step)
        assertNull(scene.tagged(HEADS_UP_OPEN_TAG))
        assertTrue(scene.opened.isEmpty())
    }

    @Test
    fun theWaitingCardShowsTheStepsAgain() = page().use { scene ->
        scene.pressTag("service-apple-music")
        scene.waitFor("the heads-up sheet opens") { scene.tagged(HEADS_UP_OPEN_TAG) != null }
        scene.pressTag(HEADS_UP_OPEN_TAG)
        scene.waitFor("the sheet closes") { scene.tagged(HEADS_UP_OPEN_TAG) == null }
        scene.pressWords(SHOW_THE_STEPS)
        scene.waitFor("the sheet is back") { scene.tagged(HEADS_UP_OPEN_TAG) != null }
        assertEquals(listOf(apple), scene.opened)
    }
}
