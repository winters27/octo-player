package app.winters.octo.desktop.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import app.winters.octo.desktop.SidePanel
import app.winters.octo.desktop.a11y.A11yScene
import app.winters.octo.desktop.a11y.name
import app.winters.octo.desktop.settings.AppSettings
import app.winters.octo.desktop.settings.themes
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.pickTheme
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.swing.SwingUtilities

// The drawer's Remove, drawn in the whole window against a pretend server
// listing octoAcquisitions 6: a held song with Keep anyway and Remove, a
// song waiting for YouTube with Remove alone, an album holding one track and
// one holding several, a running download that offers neither, the question
// for each, the server's refusal under a row, and a log's control line.
@OptIn(ExperimentalComposeUiApi::class)
class DownloadsRemoveShotsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun inTheme(theme: ThemeChoice): (AppSettings) -> AppSettings = { settings ->
        val picked = pickTheme(settings.appearance.themes, theme)
        settings.copy(
            appearance = settings.appearance.copy(
                ambientGlow = false,
                theme = picked.theme,
                themeLight = picked.light,
                themeDark = picked.dark,
                themeMatch = picked.match,
            ),
        )
    }

    private fun row(key: String, title: String, album: String, at: String, note: String, extra: String = "", kind: String = "download") =
        """{"id":"${key.substringAfter(':')}","artist":"The Beatles","title":"$title","album":"$album","state":"searching","source":"Soulseek","note":"$note","startedAt":"2026-10-04T$at:00Z","updatedAt":"2026-10-04T$at:40Z","key":"$key","kind":"$kind"$extra}"""

    @Test
    fun drawTheRemoveStates() {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        // The scene's shot makes only build/shots; these go a folder down.
        java.io.File("build/shots/downloads").mkdirs()
        val heldSong = row("deezer:1", "Ticket to Ride", "Help!", "18:30", "AcoustID is off, so Octo cannot check what played", ""","keepAnyway":true,"removable":true""")
        val waitingSong = row("deezer:2", "Yesterday", "Help!", "18:12", "Waiting for YouTube", ""","removable":true""")
        val oneTrack = row("deezer:3", "Abbey Road", "Abbey Road", "18:40", "1 track waits: play it once, or keep it anyway", ""","keepAnyway":true,"heldTracks":1,"removable":true""", kind = "album")
        val severalTracks = row("deezer:4", "Rubber Soul", "Rubber Soul", "18:20", "3 tracks wait: play them once, or keep them anyway", ""","keepAnyway":true,"heldTracks":3,"removable":true""", kind = "album")
        val albumHold = row("deezer:5", "Revolver", "Revolver", "18:50", "Waiting for Soulseek", ""","removable":true""", kind = "album")
        val running = """{"id":"a1","artist":"Daft Punk","title":"Around the World","album":"Homework","state":"downloading","progress":0.62,"source":"Soulseek","startedAt":"2026-10-04T18:55:00Z","updatedAt":"2026-10-04T18:55:30Z","key":"soulseek:a1","kind":"download"}"""
        // Each theme at the usual size, then at large text (textScale 1.5): the list only, as `8-large`.
        for ((theme, scale) in listOf(ThemeChoice.Octo to 1f, ThemeChoice.Daylight to 1f, ThemeChoice.Octo to 1.5f, ThemeChoice.Daylight to 1.5f)) {
            A11yScene(
                folder.newFolder(),
                look = inTheme(theme),
                textScale = scale,
                extensions = listOf("octoAcquisitions:1,2,3,4,5,6"),
                serve = { server ->
                    server.answer(
                        "getOpenSubsonicExtensions",
                        """"openSubsonicExtensions":[{"name":"octoAcquisitions","versions":[1,2,3,4,5,6]},{"name":"octoLibraryActions","versions":[1,2]}]""",
                        type = "octo",
                    )
                    server.answer("getAcquisitions", """"acquisitions":{"acquisition":[$heldSong,$waitingSong,$oneTrack,$severalTracks,$albumHold,$running]}""", type = "octo")
                    server.answer("getUpgrades", """"upgrades":[]""", type = "octo")
                    server.answer(
                        "getAcquisition",
                        """"acquisition":${heldSong.dropLast(1)},"event":[{"at":"2026-10-04T18:30:00Z","kind":"queued","text":"Asked for"},{"at":"2026-10-04T18:30:41Z","kind":"note","text":"AcoustID is off, so Octo cannot check what played"}]}""",
                        type = "octo",
                    )
                    server.fail("removeAcquisition", 50, "Sign in with a username to remove a download")
                },
            ).use { s ->
                val name = theme.name.lowercase()
                s.waitFor { s.app.downloads?.rows?.value?.size == 6 }
                s.onUi { s.app.showSidePanel(SidePanel.Downloads) }
                if (scale > 1f) {
                    s.shot("downloads/remove-$name-8-large", 1_500)
                    return@use
                }
                s.shot("downloads/remove-$name-1-list", 1_500)
                // The first Remove under the pointer: its hover pill clear of the status line above it.
                val remove = s.nodes().first { it.name() == "Remove" }
                s.onUi { s.scene.sendPointerEvent(PointerEventType.Move, remove.boundsInRoot.center) }
                s.shot("downloads/remove-$name-9-hover", 800)
                s.onUi { s.scene.sendPointerEvent(PointerEventType.Move, Offset(1f, 1f)) }
                val rows = s.app.downloads!!.rows.value
                fun asking(key: String, shot: String) {
                    s.onUi { askToRemove(s.app, s.app.downloads!!, rows.first { it.key == key }) }
                    s.shot("downloads/remove-$name-$shot", 1_200)
                    s.onUi { s.app.popups.close() }
                }
                asking("deezer:1", "2-question-song")
                asking("deezer:3", "3-question-album-one-track")
                asking("deezer:4", "4-question-album-several-tracks")
                asking("deezer:5", "5-question-album-hold")
                // The refusal under the row.
                s.onUi { s.app.downloads!!.remove(rows.first { it.key == "deezer:2" }) }
                s.shot("downloads/remove-$name-6-refused", 1_500)
                s.onUi { s.app.downloads!!.showLog("deezer:1") }
                s.shot("downloads/remove-$name-7-log", 2_000)
            }
        }
    }
}
