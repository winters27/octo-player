// Bring your music as it looks in 1.18.0, every state, against a pretend Octo server: the service
// tiles with their marks, each service's heads-up sheet, the wait for the file, a file being sent,
// what the server made of it, the lists with Play from the web, an opened list playing from the
// web, every Keep copies here card, a kid's account, a server too old for it, the paste sheet, and
// the player's words when the server is too busy to fetch from the web or could not find a song.
// Only when asked: OCTO_SHOTS=1 ./gradlew :desktop:test --tests '*BringMusicShotsTest*'.
// Saved under build/shots/polish/bring/.
package app.winters.octo.desktop.ui

import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.pages.askToPaste
import app.winters.octo.desktop.pages.showSection
import app.winters.octo.subsonic.ImportServiceLink
import app.winters.octo.ui.imports.IMPORT
import app.winters.octo.ui.imports.IMPORT_SERVICE_IDS
import app.winters.octo.ui.imports.webRateLimitWords
import app.winters.octo.ui.imports.webSkipWords
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.swing.SwingUtilities

class BringMusicShotsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun track(key: String, title: String, artist: String, state: String, songId: String? = null) =
        """{"key":"$key","title":"$title","artist":"$artist","album":"","seconds":240,"state":"$state","songId":${songId?.let { "\"$it\"" } ?: "null"}}"""

    private fun lists(stream: Boolean) = """[
        {"id":"apple-liked","name":"Liked Songs","source":"file","total":412,"have":340,"missing":72,"canRefresh":false,
         "streamWithoutDownloading":$stream,"streamingPlaylistId":${if (stream) "\"oi-1\"" else "null"},"keepPlaylist":true,"playlistId":"pl-1"},
        {"id":"apple-road","name":"Road trip","source":"file","total":48,"have":44,"missing":4,"keepPlaylist":true,"playlistId":"pl-2"}]"""

    private fun overview(
        totals: String,
        trickle: String = """{"state":"idle","perHour":20}""",
        approval: String = "null",
        stream: Boolean = true,
    ) = """"imports":{"lists":${lists(stream)},"approval":$approval,"totals":$totals,"trickle":$trickle}"""

    private val ready = """{"onServer":340,"playsFromWeb":72,"keepable":72,"etaHoursIfAll":4}"""

    @Test
    fun drawBringYourMusic() {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        FakeServer().use { server ->
            PolishShotsTest.Rig(folder, PolishData.library(100), server).use { rig ->
                server.answer(
                    "getOpenSubsonicExtensions",
                    """"openSubsonicExtensions":[{"name":"songLyrics","versions":[1]},{"name":"octoImports","versions":[1,2,3]}]""",
                    type = "octo",
                )
                server.answer("getImportServices", """"importServices":{"services":[${IMPORT_SERVICE_IDS.joinToString(",") { id ->
                    """{"id":"$id","name":"${NAMES[id] ?: id}","exportUrl":"https://www.tunemymusic.com/transfer/$id-to-file","tile":"${NAMES[id] ?: id}"}"""
                }}]}""", type = "octo")
                server.answer("importFile", """"importAction":{"ok":true,"message":"Read 2 lists, 460 songs.","listIds":["apple-liked","apple-road"]}""", type = "octo")
                server.answer("getImports", overview(ready), type = "octo")
                server.answer(
                    "getImport",
                    """"import":{"list":{"id":"apple-liked","name":"Liked Songs","source":"file","total":412,"have":340,"missing":72,
                    "streamWithoutDownloading":true,"streamingPlaylistId":"oi-1"},"tracks":[
                      ${track("s:1", "Teardrop", "Massive Attack", "have")},
                      ${track("s:2", "Nightcall", "Kavinsky", "missing", "ext-yt-1")},
                      ${track("s:3", "Pink + White", "Frank Ocean", "missing", "ext-yt-2")},
                      ${track("s:4", "Time to Pretend", "MGMT", "notFound")}]}""",
                    type = "octo",
                )
                rig.signIn()
                val app = rig.app
                fun read(answer: String) {
                    server.answer("getImports", answer, type = "octo")
                    runBlocking { app.imports.refresh() }
                }
                for (size in listOf(PolishShotsTest.Size.Hd, PolishShotsTest.Size.Min)) {
                    rig.scene(size) { scene ->
                        val at = "bring/${size.label}"
                        fun open(section: String, then: () -> Unit = {}) {
                            rig.reset(scene)
                            SwingUtilities.invokeAndWait {
                                showSection(IMPORT, section)
                                app.navigator.go(Page.Imports)
                                then()
                            }
                        }
                        read(overview(ready))
                        open("get") { app.imports.backToServices() }
                        rig.shot(scene, "$at/choose", 2_000)
                        val sheets = if (size == PolishShotsTest.Size.Hd) IMPORT_SERVICE_IDS else listOf("apple-music", "yandex-music")
                        for (id in sheets) {
                            open("get") {
                                app.imports.backToServices()
                                app.imports.choose(service(id))
                            }
                            rig.shot(scene, "$at/heads-up-$id", 1_500)
                        }
                        open("get") { app.imports.openExport(service("apple-music")) }
                        rig.shot(scene, "$at/waiting", 1_500)
                        server.respond("importFile") {
                            Thread.sleep(4_000)
                            MockResponse.Builder().body(server.ok(""""importAction":{"ok":true,"message":"Read 2 lists, 460 songs.","listIds":["apple-liked","apple-road"]}""", type = "octo")).build()
                        }
                        open("get") { app.imports.sendFile("Apple Music.csv", "Track name,Artist name\nAngel,Massive Attack\n".toByteArray()) }
                        rig.shot(scene, "$at/sending", 1_000)
                        rig.shot(scene, null, 4_000)
                        rig.shot(scene, "$at/sent", 1_500)
                        open("get") { app.imports.backToServices() }
                        rig.shot(scene, null, 500)
                        open("lists")
                        rig.shot(scene, "$at/lists-keep-ready", 1_500)
                        for ((name, answer) in listOf(
                            "keep-approval" to overview(ready, approval = """{"needed":true,"by":"jordan"}"""),
                            "keep-asked" to overview(ready, approval = """{"needed":true,"by":"jordan","askedUtc":"2026-12-16T10:00:00Z"}"""),
                            "keep-progress" to overview("""{"onServer":340,"playsFromWeb":60,"saving":12,"keepable":60,"etaHoursLeft":2}""", trickle = """{"state":"running","perHour":20,"done":8}"""),
                            "keep-paused" to overview("""{"onServer":340,"playsFromWeb":60,"saving":12,"keepable":60}""", trickle = """{"state":"paused","perHour":20,"done":8}"""),
                            "keep-full" to overview("""{"onServer":340,"playsFromWeb":72,"keepable":72,"spaceUsedBytes":10000000000,"spaceLimitBytes":10000000000}"""),
                            "keep-off" to overview(ready, trickle = """{"state":"idle","perHour":0}"""),
                            "keep-done" to overview("""{"onServer":408,"noCopy":4}""").replace("\"keepPlaylist\":true,\"playlistId\":\"pl-2\"", "\"keepPlaylist\":true,\"playlistId\":\"pl-2\",\"getMissing\":true"),
                            "lists-no-web" to overview(ready, stream = false),
                        )) {
                            read(answer)
                            open("lists")
                            rig.shot(scene, "$at/$name", 1_500)
                        }
                        read(overview(ready))
                        open("lists") { app.imports.open("apple-liked") }
                        rig.shot(scene, "$at/list-open-web", 2_000)
                        SwingUtilities.invokeAndWait { app.imports.close() }
                        open("link")
                        rig.shot(scene, "$at/link", 1_500)
                        open("trickle")
                        rig.shot(scene, "$at/trickle", 1_500)
                        open("get") { askToPaste(app.popups, app.imports) }
                        rig.shot(scene, "$at/paste", 1_500)
                        rig.reset(scene)
                        SwingUtilities.invokeAndWait {
                            app.navigator.go(Page.Home)
                            app.notice = webRateLimitWords(240)
                        }
                        rig.shot(scene, "$at/notice-web-busy", 1_200)
                        rig.reset(scene)
                        SwingUtilities.invokeAndWait {
                            app.navigator.go(Page.Home)
                            app.notice = webSkipWords("Nightcall")
                        }
                        rig.shot(scene, "$at/notice-web-skipped", 1_200)
                    }
                }
                server.answer(
                    "getOpenSubsonicExtensions",
                    """"openSubsonicExtensions":[{"name":"songLyrics","versions":[1]},{"name":"octoImports","versions":[1,2,3]},{"name":"octoFamily","versions":[1]}]""",
                    type = "octo",
                )
                server.answer(
                    "getFamily",
                    """"family":{"me":{"username":"winters","displayName":"Robin","role":"Kid","managed":true,"ownerName":"jordan",
                    "abilities":{"addToLibrary":"Request","importPlaylists":true,"cleanOnly":true}}}""",
                    type = "octo",
                )
                rig.signIn()
                runBlocking { app.family.plan() }
                read(overview(ready, stream = false))
                rig.scene(PolishShotsTest.Size.Hd) { scene ->
                    rig.reset(scene)
                    SwingUtilities.invokeAndWait {
                        showSection(IMPORT, "lists")
                        app.navigator.go(Page.Imports)
                    }
                    rig.shot(scene, "bring/1080p/kid-lists", 1_500)
                }
                server.fail("getImports", 70, "not found")
                server.answer("getOpenSubsonicExtensions", """"openSubsonicExtensions":[{"name":"songLyrics","versions":[1]}]""", type = "octo")
                rig.signIn()
                rig.scene(PolishShotsTest.Size.Hd) { scene ->
                    rig.reset(scene)
                    SwingUtilities.invokeAndWait { app.navigator.go(Page.Imports) }
                    rig.shot(scene, "bring/1080p/old-server", 2_000)
                }
            }
        }
    }

    private fun service(id: String) = ImportServiceLink(id, NAMES[id] ?: id, "https://www.tunemymusic.com/transfer/$id-to-file", NAMES[id] ?: id)

    private companion object {
        val NAMES = mapOf(
            "spotify" to "Spotify",
            "apple-music" to "Apple Music",
            "youtube-music" to "YouTube Music",
            "amazon-music" to "Amazon Music",
            "tidal" to "TIDAL",
            "deezer" to "Deezer",
            "qobuz" to "Qobuz",
            "soundcloud" to "SoundCloud",
            "pandora" to "Pandora",
            "youtube" to "YouTube",
            "yandex-music" to "Yandex Music",
        )
    }
}
