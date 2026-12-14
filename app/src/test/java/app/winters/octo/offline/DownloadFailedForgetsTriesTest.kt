package app.winters.octo.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// A download keeps how many times it broke off only while it may still be
// tried again by itself.
class DownloadFailedForgetsTriesTest {
    private val key = "server:h|s1"

    @Test
    fun aRefusedAnswerFailsAtOnceAndKeepsNoCount() {
        val tries = DownloadTries()
        assertEquals(DownloadTries.Next.Failed, tries.brokeOff(key, offline = false, signInPage = false, refused = true))
        assertEquals(0, tries.kept)
    }

    @Test
    fun aBrokenConnectionIsTriedAgainThenFailsAndKeepsNoCount() {
        val tries = DownloadTries(limit = 3)
        assertEquals(DownloadTries.Next.TryAgain, tries.brokeOff(key, offline = false, signInPage = false, refused = false))
        assertEquals(1, tries.kept)
        assertEquals(DownloadTries.Next.TryAgain, tries.brokeOff(key, offline = false, signInPage = false, refused = false))
        assertEquals(DownloadTries.Next.Failed, tries.brokeOff(key, offline = false, signInPage = false, refused = false))
        assertEquals(0, tries.kept)
    }

    @Test
    fun aSignInPageOrNoConnectionKeepsNoCount() {
        val tries = DownloadTries()
        assertEquals(DownloadTries.Next.TryAgain, tries.brokeOff(key, offline = false, signInPage = false, refused = false))
        assertEquals(DownloadTries.Next.SignInPage, tries.brokeOff(key, offline = false, signInPage = true, refused = false))
        assertEquals(0, tries.kept)
        assertEquals(DownloadTries.Next.TryAgain, tries.brokeOff("server:h|s2", offline = false, signInPage = false, refused = false))
        assertEquals(DownloadTries.Next.WaitForConnection, tries.brokeOff("server:h|s2", offline = true, signInPage = false, refused = false))
        assertEquals(0, tries.kept)
    }

    @Test
    fun aRetryByHandStartsTheCountAfresh() {
        val tries = DownloadTries(limit = 3)
        assertEquals(DownloadTries.Next.TryAgain, tries.brokeOff(key, offline = false, signInPage = false, refused = false))
        assertEquals(DownloadTries.Next.TryAgain, tries.brokeOff(key, offline = false, signInPage = false, refused = false))
        tries.forget(key)
        assertEquals(0, tries.kept)
        assertEquals(DownloadTries.Next.TryAgain, tries.brokeOff(key, offline = false, signInPage = false, refused = false))
        assertEquals(DownloadTries.Next.TryAgain, tries.brokeOff(key, offline = false, signInPage = false, refused = false))
    }

    // The downloads count their tries only through the rule above.
    @Test
    fun downloadsCountTheirTriesThroughTheRule() {
        val source = File(System.getProperty("octo.mainSources")!!, "app/winters/octo/offline/OfflineDownloads.kt").readText()
        assertTrue(source.contains("private val tries = DownloadTries()"))
        assertFalse(Regex("""\btries\[""").containsMatchIn(source))
        assertFalse(Regex("""\btries\.remove""").containsMatchIn(source))
    }
}
