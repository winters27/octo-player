package app.winters.octo.backup

import app.winters.octo.playback.ResumeWindow
import app.winters.octo.player.MemoryPrefs
import app.winters.octo.player.PlayerPrefs
import app.winters.octo.player.PlayerSettings
import app.winters.octo.player.StreamPrefs
import app.winters.octo.player.keys
import app.winters.octo.player.phoneThatRanAnOlderApp
import app.winters.octo.player.storedPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResumeWindowBackupTest {
    @get:Rule val folder = TemporaryFolder()

    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)

    @After
    fun close() = runBlocking { job.cancelAndJoin() }

    @Test
    fun dataStoreRoundTripWritesAndMirrorsBothKeys() = runBlocking {
        val store = MemoryPrefs()
        val settings = PlayerSettings(store)

        settings.setResumeWindow(ResumeWindow.Min30)
        assertEquals(ResumeWindow.Min30.name, store.keys()["resume_window"])
        assertEquals(false, store.keys()["resume_always"])
        assertEquals(ResumeWindow.Min30, settings.prefs.first().resumeWindow)
        assertFalse(settings.prefs.first().resumeAlways)

        settings.setResumeWindow(ResumeWindow.Always)
        assertEquals(ResumeWindow.Always.name, store.keys()["resume_window"])
        assertEquals(true, store.keys()["resume_always"])
        assertEquals(ResumeWindow.Always, settings.prefs.first().resumeWindow)
        assertTrue(settings.prefs.first().resumeAlways)

        settings.setResumeAlways(false)
        assertEquals(ResumeWindow.Min10.name, store.keys()["resume_window"])
        assertEquals(false, store.keys()["resume_always"])

        settings.restore(PlayerPrefs(resumeBluetooth = true, resumeWindow = ResumeWindow.Hour1), StreamPrefs())
        assertEquals(ResumeWindow.Hour1.name, store.keys()["resume_window"])
        assertEquals(false, store.keys()["resume_always"])
        assertEquals(ResumeWindow.Hour1, settings.prefs.first().resumeWindow)
    }

    @Test
    fun rawKeyReadUpgradesLegacyResumeAlways() = runBlocking {
        suspend fun read(keys: Map<String, Any>): PlayerPrefs =
            PlayerSettings(MemoryPrefs(storedPrefs(keys))).prefs.first()

        assertEquals(ResumeWindow.Min10, read(emptyMap()).resumeWindow)
        assertEquals(ResumeWindow.Always, read(mapOf("resume_always" to true)).resumeWindow)
        assertTrue(read(mapOf("resume_always" to true)).resumeAlways)
        assertEquals(ResumeWindow.Min10, read(mapOf("resume_always" to false)).resumeWindow)
        assertEquals(ResumeWindow.Min5, read(mapOf("resume_window" to "Min5")).resumeWindow)
    }

    @Test
    fun downgradeMismatchReconcilesOnceOnFirstDataStoreRead() = runBlocking {
        val toggledOn = phoneThatRanAnOlderApp(
            folder.newFolder(),
            scope,
            mapOf("resume_window" to ResumeWindow.Min30.name, "resume_always" to true),
        )
        val onPrefs = PlayerSettings(toggledOn).prefs.first()
        assertEquals(ResumeWindow.Always, onPrefs.resumeWindow)
        assertTrue(onPrefs.resumeAlways)
        assertEquals(ResumeWindow.Always.name, toggledOn.keys()["resume_window"])
        assertEquals(true, toggledOn.keys()["resume_always"])

        val toggledOff = phoneThatRanAnOlderApp(
            folder.newFolder(),
            scope,
            mapOf("resume_window" to ResumeWindow.Always.name, "resume_always" to false),
        )
        val offPrefs = PlayerSettings(toggledOff).prefs.first()
        assertEquals(ResumeWindow.Min10, offPrefs.resumeWindow)
        assertFalse(offPrefs.resumeAlways)
        assertEquals(ResumeWindow.Min10.name, toggledOff.keys()["resume_window"])
        assertEquals(false, toggledOff.keys()["resume_always"])
    }
}
