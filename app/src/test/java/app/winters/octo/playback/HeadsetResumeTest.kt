package app.winters.octo.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSessionService
import app.winters.octo.connect.ConnectOffer
import app.winters.octo.connect.MoveHereCues
import app.winters.octo.player.PlayerPrefs
import app.winters.octo.subsonic.ConnectNowPlaying
import app.winters.octo.subsonic.ConnectPlace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadsetResumeTest {
    private val both = PlayerPrefs(resumeWired = true, resumeBluetooth = true)
    private val now = 100 * 60_000L

    private fun decide(
        kind: HeadsetKind = HeadsetKind.Bluetooth,
        prefs: PlayerPrefs = both,
        playing: Boolean = false,
        hasQueue: Boolean = true,
        lostOutputAt: Long? = now - 60_000,
    ) = shouldResumeOnConnect(kind, prefs, playing, hasQueue, lostOutputAt, now)

    @Test
    fun resumesWhenTheOutputWentAwayRecently() {
        assertTrue(decide())
        assertTrue(decide(kind = HeadsetKind.Wired))
        assertTrue(decide(lostOutputAt = now - RESUME_WINDOW_MS))
    }

    @Test
    fun notPastTheWindow() {
        assertFalse(decide(lostOutputAt = now - RESUME_WINDOW_MS - 1))
    }

    // A paused service leaves the foreground at Media3's timeout and is
    // stopped soon after, so the window can be no longer, and the settings
    // say the same number.
    @Test
    @OptIn(UnstableApi::class)
    fun theWindowIsMedia3sForegroundLimitAndTheWordsFollowIt() {
        assertEquals(MediaSessionService.DEFAULT_FOREGROUND_SERVICE_TIMEOUT_MS, ResumeWindow.Min10.windowMs)
        assertTrue(RESUME_WINDOW_MS <= MediaSessionService.DEFAULT_FOREGROUND_SERVICE_TIMEOUT_MS)
        assertEquals("in the last 5 minutes", resumeWindowWords(ResumeWindow.Min5))
        assertEquals("in the last 10 minutes", resumeWindowWords())
        assertEquals("in the last 30 minutes", resumeWindowWords(ResumeWindow.Min30))
        assertEquals("in the last hour", resumeWindowWords(ResumeWindow.Hour1))
        assertEquals("Resume anyway", resumeWindowWords(ResumeWindow.Always))
        assertFalse(ResumeWindow.Min5.exceedsForegroundLimit)
        assertFalse(ResumeWindow.Min10.exceedsForegroundLimit)
        assertTrue(ResumeWindow.Min30.exceedsForegroundLimit)
        assertTrue(ResumeWindow.Hour1.exceedsForegroundLimit)
        assertTrue(ResumeWindow.Always.exceedsForegroundLimit)
    }

    @Test
    fun eachConfiguredResumeWindowEnforcesItsOwnCutoff() {
        val five = both.copy(resumeWindow = ResumeWindow.Min5)
        assertTrue(decide(prefs = five, lostOutputAt = now - 5 * 60_000L))
        assertFalse(decide(prefs = five, lostOutputAt = now - 5 * 60_000L - 1))

        val thirty = both.copy(resumeWindow = ResumeWindow.Min30)
        assertTrue(decide(prefs = thirty, lostOutputAt = now - 30 * 60_000L))
        assertFalse(decide(prefs = thirty, lostOutputAt = now - 30 * 60_000L - 1))

        val hour = both.copy(resumeWindow = ResumeWindow.Hour1)
        assertTrue(decide(prefs = hour, lostOutputAt = now - 60 * 60_000L))
        assertFalse(decide(prefs = hour, lostOutputAt = now - 60 * 60_000L - 1))

        val anyway = both.copy(resumeWindow = ResumeWindow.Always)
        assertTrue(decide(prefs = anyway, lostOutputAt = null))
        assertTrue(decide(prefs = anyway, lostOutputAt = now - 24 * 60 * 60_000L))
        assertFalse(decide(prefs = PlayerPrefs(resumeWindow = ResumeWindow.Always), lostOutputAt = null))
    }

    @Test
    fun resolveAndReconcileResumeWindowPreserveLegacyAlwaysAndDowngradeEdits() {
        assertEquals(ResumeWindow.Min10, resolveResumeWindow(null, null))
        assertEquals(ResumeWindow.Min10, resolveResumeWindow(null, false))
        assertEquals(ResumeWindow.Always, resolveResumeWindow(null, true))
        assertEquals(ResumeWindow.Min30, resolveResumeWindow("Min30", null))
        assertEquals(ResumeWindow.Min30, resolveResumeWindow("Min30", false))
        assertEquals(ResumeWindow.Always, resolveResumeWindow("Always", true))
        assertEquals(ResumeWindow.Min10, resolveResumeWindow("UnknownFutureWindow", false))
        assertEquals(ResumeWindow.Always, resolveResumeWindow("UnknownFutureWindow", true))

        // Downgrade reconciliation: older app toggled resume_always away from mirror.
        assertTrue(needsResumeWindowReconcile("Min30", true))
        assertEquals(ResumeWindow.Always, resolveResumeWindow("Min30", true))
        assertTrue(needsResumeWindowReconcile("Always", false))
        assertEquals(ResumeWindow.Min10, resolveResumeWindow("Always", false))
        assertFalse(needsResumeWindowReconcile("Min30", false))
        assertFalse(needsResumeWindowReconcile("Min30", null))
    }

    @Test
    fun activePhoneOrVoipCallSuppressesResumeAndMoveHereCue() {
        assertFalse(isInCallAudioMode(android.media.AudioManager.MODE_NORMAL))
        assertTrue(isInCallAudioMode(android.media.AudioManager.MODE_RINGTONE))
        assertTrue(isInCallAudioMode(android.media.AudioManager.MODE_IN_CALL))
        assertTrue(isInCallAudioMode(android.media.AudioManager.MODE_IN_COMMUNICATION))
        assertTrue(isInCallAudioMode(4)) // MODE_CALL_SCREENING
        assertTrue(isInCallAudioMode(5)) // MODE_CALL_REDIRECT
        assertTrue(isInCallAudioMode(6)) // MODE_COMMUNICATION_REDIRECT

        val anyway = both.copy(resumeWindow = ResumeWindow.Always, resumeAlways = true)
        assertFalse(shouldResumeOnConnect(HeadsetKind.Bluetooth, anyway, false, true, now - 5_000, now, inCall = true))

        val offer = MutableStateFlow<ConnectOffer>(playingOn(9, "call-test"))
        val cue = Cue(offer)
        var resumed = 0
        dispatchHeadsetConnect(resume = false, playingHere = false, cue = cue.cues, inCall = true) { resumed += 1 }
        assertEquals(0, resumed)
        assertTrue("connecting earbuds during a call must not post Move here cue", cue.posted.isEmpty())
        cue.scope.cancel()
    }

    @Test
    fun notWhenPausedSomeOtherWay() {
        assertFalse(decide(lostOutputAt = null))
    }

    @Test
    fun eachKindHasItsOwnSwitch() {
        assertFalse(decide(kind = HeadsetKind.Wired, prefs = PlayerPrefs(resumeBluetooth = true)))
        assertFalse(decide(kind = HeadsetKind.Bluetooth, prefs = PlayerPrefs(resumeWired = true)))
        assertTrue(decide(kind = HeadsetKind.Wired, prefs = PlayerPrefs(resumeWired = true)))
    }

    @Test
    fun offByDefault() {
        assertFalse(decide(prefs = PlayerPrefs()))
        assertFalse(decide(kind = HeadsetKind.Wired, prefs = PlayerPrefs()))
    }

    @Test
    fun alwaysPlayIgnoresWhyItPaused() {
        val always = both.copy(resumeAlways = true)
        assertTrue(decide(prefs = always, lostOutputAt = null))
        assertTrue(decide(prefs = always, lostOutputAt = now - 5 * RESUME_WINDOW_MS))
        // But still only for a kind that is switched on.
        assertFalse(decide(prefs = PlayerPrefs(resumeAlways = true), lostOutputAt = null))
    }

    @Test
    fun nothingWhenAlreadyPlayingOrNothingQueued() {
        assertFalse(decide(playing = true))
        assertFalse(decide(hasQueue = false))
        assertFalse(decide(prefs = both.copy(resumeAlways = true), hasQueue = false))
    }

    @Test
    fun anOutputThatGoesAwayWhileThePersonHadPausedIsNotNoted() {
        val noisy = androidx.media3.common.Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
        val asked = androidx.media3.common.Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
        // Playing, then unplugged: noted, so reconnecting resumes.
        assertEquals(now, lostOutputAfter(wasPlaying = true, playWhenReady = false, reason = noisy, lostOutputAt = null, now = now))
        // Paused by the person, then unplugged: the player still says why,
        // and reconnecting must not start the music.
        assertNull(lostOutputAfter(wasPlaying = false, playWhenReady = false, reason = noisy, lostOutputAt = null, now = now))
        // A pause the person makes, or playing again, forgets it.
        assertNull(lostOutputAfter(wasPlaying = true, playWhenReady = false, reason = asked, lostOutputAt = now, now = now))
        assertNull(lostOutputAfter(wasPlaying = false, playWhenReady = true, reason = asked, lostOutputAt = now, now = now))
    }

    // Octo Connect: earbuds going in never take the music from another of
    // the person's devices that is playing, whatever the settings say.
    @Test
    fun notWhileAnotherDevicePlays() {
        assertFalse(shouldResumeOnConnect(HeadsetKind.Bluetooth, both, false, true, now - 60_000, now, playingElsewhere = true))
        assertFalse(shouldResumeOnConnect(HeadsetKind.Wired, both.copy(resumeAlways = true), false, true, null, now, playingElsewhere = true))
        assertTrue(shouldResumeOnConnect(HeadsetKind.Bluetooth, both, false, true, now - 60_000, now, playingElsewhere = false))
    }

    @Test
    fun aClockGoingBackDoesNotCount() {
        assertFalse(decide(lostOutputAt = now + 1_000))
    }

    @Test
    fun devicesAreSortedIntoKinds() {
        // Wired headphones, a wired headset, a USB headset.
        assertEquals(HeadsetKind.Wired, headsetKind(4))
        assertEquals(HeadsetKind.Wired, headsetKind(3))
        assertEquals(HeadsetKind.Wired, headsetKind(22))
        // Bluetooth music, and Bluetooth LE headsets and speakers.
        assertEquals(HeadsetKind.Bluetooth, headsetKind(8))
        assertEquals(HeadsetKind.Bluetooth, headsetKind(26))
        assertEquals(HeadsetKind.Bluetooth, headsetKind(27))
        // The speaker, and Bluetooth for calls, are not headphones coming back.
        assertNull(headsetKind(2))
        assertNull(headsetKind(7))
    }

    private fun playingOn(session: Long, song: String) = ConnectOffer.Playing(
        ConnectPlace(baseDeviceId = "pc", deviceId = "pc-1", name = "Desk PC", live = true, playing = true, session = session, current = ConnectNowPlaying(trackId = song, title = song)),
    )

    private class Cue(offer: MutableStateFlow<ConnectOffer>) {
        val posted = mutableListOf<ConnectOffer.Playing>()
        var cancels = 0
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val cues = MoveHereCues(offer, scope, { posted += it }, { cancels += 1 })
    }

    @Test
    fun idlePhoneWithMusicElsewherePostsMoveHereCue() {
        val offer = MutableStateFlow<ConnectOffer>(playingOn(5, "a"))
        val cue = Cue(offer)
        cue.cues.earbudsIn(playingHere = true)
        assertTrue("a phone already playing gets no cue", cue.posted.isEmpty())
        cue.cues.earbudsIn(playingHere = false)
        assertEquals(listOf("Desk PC"), cue.posted.map { it.place.name })
        assertTrue(cue.cues.stillOffered())
        offer.value = ConnectOffer.None
        cue.cues.earbudsIn(playingHere = false)
        assertEquals("nothing playing elsewhere, no cue", 1, cue.posted.size)
        cue.scope.cancel()
    }

    @Test
    fun cueClearsWhenOfferEnds() {
        val offer = MutableStateFlow<ConnectOffer>(playingOn(5, "a"))
        val cue = Cue(offer)
        cue.cues.earbudsIn(playingHere = false)
        offer.value = playingOn(5, "b")
        assertEquals("a song change there keeps it", 0, cue.cancels)
        offer.value = ConnectOffer.Resume(offer.value.let { (it as ConnectOffer.Playing).place.copy(playing = false) }, live = true, ageMs = null)
        assertEquals(1, cue.cancels)
        assertFalse(cue.cues.stillOffered())
        cue.scope.cancel()
    }

    @Test
    fun cueOnlyPostsWhenLocalResumeDoesNotProceed() {
        val offer = MutableStateFlow<ConnectOffer>(playingOn(5, "a"))
        val cue = Cue(offer)
        var resumed = 0
        dispatchHeadsetConnect(resume = true, playingHere = false, cue = cue.cues) { resumed += 1 }
        assertEquals(1, resumed)
        assertTrue("resuming locally must not post a phantom Move here cue", cue.posted.isEmpty())

        dispatchHeadsetConnect(resume = false, playingHere = false, cue = cue.cues) { resumed += 1 }
        assertEquals(1, resumed)
        assertEquals(listOf("Desk PC"), cue.posted.map { it.place.name })
        cue.scope.cancel()
    }

    @Test
    fun moveHereCueSuppressesEarbudNotificationWhenPlaySeparatelyIsOn() {
        val offer = MutableStateFlow<ConnectOffer>(playingOn(5, "a"))
        val posted = mutableListOf<ConnectOffer.Playing>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val cues = MoveHereCues(offer, scope, { posted += it }, {}, pauseWhenElsewhere = { false })
        cues.earbudsIn(playingHere = false)
        assertTrue("Play separately suppresses the earbud Move here notification", posted.isEmpty())
        scope.cancel()
    }
}
