package app.winters.octo.diagnostics

import app.winters.octo.connection.StoredConnection
import app.winters.octo.connection.encodeConnection
import app.winters.octo.data.KeptServers
import app.winters.octo.subsonic.AuthMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashSwitchShownTest {
    @Test
    fun anOctoServerSignedInShowsTheSwitch() {
        assertTrue(crashSwitchShown(kept(octoServer())))
    }

    @Test
    fun octoAwayFromHomeKnownByItsExtensionsShowsTheSwitch() {
        val away = octoServer(octo = false).copy(serverType = "navidrome", extensions = setOf("octoLyrics:1"))
        assertTrue(crashSwitchShown(kept(away)))
    }

    @Test
    fun plainNavidromeASignedOutServerAnApiKeyAndNoServerShowNoSwitch() {
        assertFalse(crashSwitchShown(kept(octoServer(octo = false))))
        assertFalse(crashSwitchShown(kept(octoServer(signedIn = false))))
        assertFalse(crashSwitchShown(kept(octoServer(signedIn = true).copy(signedOut = true))))
        assertFalse(crashSwitchShown(kept(octoServer().copy(connection = encodeConnection(StoredConnection(authMode = AuthMode.ApiKey))))))
        assertFalse(crashSwitchShown(KeptServers()))
    }

    @Test
    fun theServerInUseDecidesNotTheOthersKept() {
        val octo = octoServer(id = "a")
        val navidrome = octoServer(id = "b", octo = false)
        assertTrue(crashSwitchShown(kept(octo, navidrome, active = "a")))
        assertFalse(crashSwitchShown(kept(octo, navidrome, active = "b")))
    }

    @Test
    fun theFactsAreTheStoredListAloneAndNoServerIsNoFacts() {
        assertNull(serverFactsOf(null))
        val facts = checkNotNull(serverFactsOf(octoServer(label = "Home")))
        assertEquals("Home", facts.label)
        assertTrue(facts.signedIn)
        assertFalse(facts.apiKey)
        assertTrue(facts.octo)
    }
}
