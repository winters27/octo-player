package app.winters.octo.diagnostics.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OctoServerRuleTest {
    @Test
    fun aServerIsOctoWhenProbedNamedSoOrListingAnOctoExtension() {
        assertTrue(isOctoServer(true, null, emptySet()))
        assertTrue(isOctoServer(false, "OCTO", emptySet()))
        assertTrue(isOctoServer(false, "navidrome", setOf("songInfo", "octoRadio")))
        assertFalse(isOctoServer(false, "navidrome", setOf("songInfo")))
        assertFalse(isOctoServer(false, null, emptySet()))
    }

    @Test
    fun aReportIsKeptUnlessTheSwitchIsOnAndTheServerIsSignedInOctoAndNotAnApiKey() {
        val good = ServerFacts("Home", signedIn = true, apiKey = false, octo = true)
        assertFalse(CrashRules.kept(good, true))
        assertTrue(CrashRules.kept(good, false))
        assertTrue(CrashRules.kept(null, true))
        assertTrue(CrashRules.kept(good.copy(signedIn = false), true))
        assertTrue(CrashRules.kept(good.copy(apiKey = true), true))
        assertTrue(CrashRules.kept(good.copy(octo = false), true))
        assertEquals(CrashState.Waiting, CrashRules.stateAtCollection(good, true))
        assertEquals(CrashState.Kept, CrashRules.stateAtCollection(good, false))
    }
}
