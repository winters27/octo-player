package app.winters.octo.ui.imports

import app.winters.octo.subsonic.ImportServiceLink
import app.winters.octo.subsonic.ServerWords
import app.winters.octo.ui.family.FamilyFakeServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

// Bring your music: which export pages open, the heads-up sheet a tile opens first, the export
// page opened only from its Open button and exactly as the server sent it, the wait for the file,
// and the server's words shown only when they are in the language the app shows.
class GetMyMusicTest {
    private val server = FamilyFakeServer()
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val opened = CopyOnWriteArrayList<String>()

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    private val spotify = ImportServiceLink("spotify", "Spotify", "https://www.tunemymusic.com/transfer/spotify-to-file", "Spotify")
    private val apple = ImportServiceLink("apple-music", "Apple Music", "https://www.tunemymusic.com/transfer/apple-music-to-file", "Apple Music")

    private fun until(check: () -> Boolean) = runBlocking { withTimeout(5_000) { while (!check()) delay(20) } }

    private fun octo(versions: String = "[1,2]", spotifyConnect: Boolean = false, appleUrl: String = apple.exportUrl) {
        server.answer("getOpenSubsonicExtensions") { """"openSubsonicExtensions":[{"name":"octoImports","versions":$versions}]""" }
        server.answer("getImports") { """"imports":{"lists":[],"trickle":{"state":"idle"}}""" }
        server.answer("getImportServices") {
            """"importServices":{"services":[
            {"id":"spotify","name":"Spotify","exportUrl":"${spotify.exportUrl}","tile":"Spotify"},
            {"id":"apple-music","name":"Apple Music","exportUrl":"$appleUrl","tile":"Apple Music"},
            {"id":"bad","name":"Bad","exportUrl":"https://evil.example.com/transfer","tile":"Bad"}],
            "spotifyConnect":$spotifyConnect}"""
        }
    }

    private fun model(): ImportModel {
        val model = ImportModel({ server.client() }, scope, openUrl = { opened += it }, busyPollMs = 30, idlePollMs = 30)
        model.watch()
        return model
    }

    @Test
    fun onlyTuneMyMusicOverHttpsOpens() {
        assertEquals("https://www.tunemymusic.com/transfer/spotify-to-file", tuneMyMusicUrl("https://www.tunemymusic.com/transfer/spotify-to-file"))
        assertEquals("https://tunemymusic.com/transfer/tidal-to-file", tuneMyMusicUrl(" https://tunemymusic.com/transfer/tidal-to-file "))
        assertEquals("https://www.tunemymusic.com/", tuneMyMusicUrl("HTTPS://WWW.TuneMyMusic.com"))
        for (refused in listOf(
            "http://www.tunemymusic.com/transfer/spotify-to-file",
            "https://tunemymusic.com.evil.example/transfer",
            "https://evil.example/tunemymusic.com",
            "https://app.tunemymusic.com/transfer",
            "https://tunemymusic.com@evil.example/",
            "https://user:pass@tunemymusic.com/",
            "https://www.tunemymusic.com:8443/transfer",
            "javascript:alert(1)",
            "intent://tunemymusic.com#Intent;end",
            "file:///sdcard/Download/x.csv",
            "",
            "not a link",
        )) {
            assertNull(refused, tuneMyMusicUrl(refused))
        }
    }

    @Test
    fun theWaitSaysWhichTileToTap() {
        assertEquals(
            "Tap the Apple Music tile, sign in, choose your playlists or Liked songs, then Export to file as CSV.",
            waitingLine(apple),
        )
        assertEquals("Waiting for your Apple Music file", waitingTitle(apple))
        assertEquals("Waiting for your file", waitingTitle(null))
        assertTrue(isImportFileName("My Library.CSV"))
        assertTrue(isImportFileName("export.zip"))
        assertTrue(!isImportFileName("song.mp3"))
    }

    @Test
    fun theTitlesSayBringYourMusic() {
        assertEquals("Bring your music", BRING_YOUR_MUSIC)
        assertEquals("Bring my music", BRING_MY_MUSIC)
        assertEquals("Use the file I just downloaded", USE_DOWNLOADED_FILE)
    }

    @Test
    fun everyServiceIsFoundByItsName_YandexMusicToo() {
        assertEquals(
            "spotify apple music youtube music amazon music tidal deezer qobuz soundcloud pandora youtube yandex music",
            IMPORT_SERVICE_WORDS,
        )
        assertEquals(11, IMPORT_SERVICE_IDS.size)
    }

    @Test
    fun aServerWithoutVersion2ShowsNoServices() {
        octo(versions = "[1]")
        val model = model()
        until { model.overview != null }
        runBlocking { delay(150) }
        assertNull(model.services)
        assertTrue(server.called("getImportServices").isEmpty())
    }

    @Test
    fun aTileShowsItsStepsBeforeAnythingOpens() {
        octo()
        val model = model()
        until { model.services != null }
        model.choose(apple)
        assertEquals(ImportStep.HeadsUp(apple, ImportStep.Choose), model.step)
        assertTrue(opened.isEmpty())
        assertNull(model.step.service)
        model.confirmOpen()
        assertEquals(listOf(apple.exportUrl), opened.toList())
        assertEquals(ImportStep.Waiting(apple), model.step)
        model.backToServices()
        assertEquals(ImportStep.Choose, model.step)
    }

    @Test
    fun theExportPageOpensExactlyAsTheServerSentIt() {
        val sent = "https://WWW.tunemymusic.com/transfer/apple-music-to-file?from=octo"
        octo(appleUrl = sent)
        val model = model()
        until { model.services != null }
        model.choose(model.services!!.services.first { it.id == "apple-music" })
        model.confirmOpen()
        assertEquals(listOf(sent), opened.toList())
    }

    @Test
    fun notNowGoesBackToTheStepUnderTheSheet() {
        octo()
        val model = model()
        until { model.services != null }
        model.choose(apple)
        model.dismissHeadsUp()
        assertEquals(ImportStep.Choose, model.step)
        model.choose(apple)
        model.confirmOpen()
        model.showSteps()
        assertEquals(ImportStep.HeadsUp(apple, ImportStep.Waiting(apple)), model.step)
        assertEquals("apple-music", model.step.waitingServiceId)
        model.choose(spotify)
        assertEquals(ImportStep.HeadsUp(spotify, ImportStep.Waiting(apple)), model.step)
        model.dismissHeadsUp()
        assertEquals(ImportStep.Waiting(apple), model.step)
        assertEquals(1, opened.size)
    }

    @Test
    fun anExportPageOffTuneMyMusicIsRefusedAtTheTap() {
        octo()
        val model = model()
        until { model.services != null }
        model.choose(model.services!!.services.last())
        assertTrue(opened.isEmpty())
        assertEquals(ImportStep.Choose, model.step)
        assertEquals(NOT_TUNEMYMUSIC, model.said)
    }

    @Test
    fun spotifyOpensItsExportPage_EvenOnAServerThatCanSignInToIt() {
        for (connect in listOf(true, false)) {
            opened.clear()
            octo(spotifyConnect = connect)
            val model = model()
            until { model.services != null }
            model.choose(spotify)
            model.confirmOpen()
            assertEquals(ImportStep.Waiting(spotify), model.step)
            assertEquals(listOf(spotify.exportUrl), opened.toList())
            model.forget()
        }
        assertTrue(server.called("importAction").isEmpty())
    }

    @Test
    fun aWaitComesBackAfterTheAppWasClosed() {
        octo()
        val model = model()
        model.restoreWaiting("apple-music")
        until { model.step is ImportStep.Waiting }
        assertEquals(ImportStep.Waiting(apple), model.step)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun aFileSentShowsTheServersWordsAndItsLists() {
        octo()
        server.answer("importFile") { """"importAction":{"ok":true,"message":"Read 2 lists, 340 songs.","listIds":["l1","l2"]}""" }
        val model = model()
        until { model.services != null }
        model.choose(apple)
        model.confirmOpen()
        model.sendFile("My Library.csv", "Track name,Artist name\nAngel,Massive Attack\n".toByteArray())
        until { model.step is ImportStep.Sent }
        val step = model.step as ImportStep.Sent
        assertEquals(ServerWords("Read 2 lists, 340 songs.", "en"), step.answer)
        assertEquals(listOf("l1", "l2"), step.listIds)
        assertEquals("Read 2 lists, 340 songs.", step.message)
        val sent = server.called("importFile").single()
        assertEquals("POST", sent.method)
        assertEquals("My Library.csv", sent.url.queryParameter("name"))
    }

    @Test
    fun serverWordsInAnotherLanguageReadInTheAppsOwn() {
        octo()
        server.language = "ru"
        server.answer("importFile") { """"importAction":{"ok":true,"message":"Прочитано: 2 списка."}""" }
        val model = model()
        until { model.services != null }
        model.useAFile()
        model.sendFile("My Library.csv", "Track name,Artist name\nAngel,Massive Attack\n".toByteArray())
        until { model.step is ImportStep.Sent }
        assertEquals("Your lists are in.", (model.step as ImportStep.Sent).message)
    }

    @Test
    fun aRefusedFileKeepsTheWaitOpenWithTheServersWords() {
        octo()
        server.answer("importFile") { """"importAction":{"ok":false,"message":"No songs found. Each line should read Artist - Title."}""" }
        val model = model()
        until { model.services != null }
        model.choose(apple)
        model.confirmOpen()
        model.sendFile("notes.txt", "hello".toByteArray())
        until { model.said != null }
        assertEquals("No songs found. Each line should read Artist - Title.", model.said)
        assertEquals(ImportStep.Waiting(apple), model.step)
    }

    @Test
    fun aFileOctoCannotReadIsNotSent() {
        octo()
        val model = model()
        until { model.services != null }
        model.useAFile()
        model.sendFile("song.mp3", byteArrayOf(1, 2, 3))
        assertEquals(NOT_A_LIST_FILE, model.said)
        model.sendFile("empty.csv", ByteArray(0))
        assertEquals(FILE_EMPTY, model.said)
        model.fileUnreadable("Liked.csv")
        assertEquals("Octo could not read Liked.csv.", model.said)
        assertEquals(ImportStep.Waiting(null), model.step)
        assertTrue(server.called("importFile").isEmpty())
    }

    @Test
    fun aPastedListIsSentAsText() {
        octo()
        server.answer("importText") { """"importAction":{"ok":true,"message":"Read 1 list, 2 songs."}""" }
        val model = model()
        until { model.services != null }
        model.sendText("Massive Attack - Angel\nMGMT - Kids")
        until { model.step is ImportStep.Sent }
        assertEquals("Read 1 list, 2 songs.", (model.step as ImportStep.Sent).message)
        assertTrue(server.called("importText").single().body!!.utf8().contains("name=Pasted"))
    }

    @Test
    fun anotherServerStartsTheVisitOver() {
        octo()
        val model = model()
        until { model.services != null }
        model.choose(apple)
        model.forget()
        assertEquals(ImportStep.Choose, model.step)
        assertNull(model.services)
    }
}
