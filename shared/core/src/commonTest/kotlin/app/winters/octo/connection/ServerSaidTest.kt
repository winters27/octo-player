package app.winters.octo.connection

import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.RequestLanguage
import app.winters.octo.subsonic.ServerWords
import app.winters.octo.subsonic.SubsonicException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

// The one place server words become screen words: shown when they are in the language the app
// shows, and the app's own words for the same outcome otherwise. The app's language also goes
// with every request.
class ServerSaidTest {
    @Test
    fun serverWordsShowOnlyInTheAppsLanguage() {
        assertEquals("Read 2 lists.", shown(ServerWords("Read 2 lists.", "en")) { "app" })
        assertEquals("Read 2 lists.", shown(ServerWords("Read 2 lists.", "en-GB")) { "app" })
        assertEquals("app", shown(ServerWords("Прочитано.", "ru")) { "app" })
        assertEquals("app", shown(ServerWords(" ", "en")) { "app" })
        assertEquals("app", shown(null) { "app" })
    }

    @Test
    fun aFailureReadsInTheServersWordsOrTheAppsOwn() {
        val refused = SubsonicException.Server(50, "No.", words = ServerWords("You have used all 10 requests this week."))
        assertEquals("You have used all 10 requests this week.", failureSaid(refused, { "unreachable" }) { "fallback" }.text())
        val bare = SubsonicException.Server(50, "No.")
        assertEquals("fallback", failureSaid(bare, { "unreachable" }) { "fallback" }.text())
        assertEquals("unreachable", failureSaid(SubsonicException.Unreachable(IOException("down")), { "unreachable" }) { "fallback" }.text())
    }

    @Test
    fun theAppsLanguageGoesWithEveryRequest_AndServerWordsFollowIt() {
        try {
            OctoStrings.setLocale(OctoLocale.Ru)
            assertEquals("ru", RequestLanguage.code)
            assertEquals("Прочитано.", shown(ServerWords("Прочитано.", "ru")) { "app" })
            assertEquals("app", shown(ServerWords("Read.", "en")) { "app" })
        } finally {
            OctoStrings.setLocale(OctoLocale.En)
        }
        assertEquals("en", RequestLanguage.code)
    }
}
