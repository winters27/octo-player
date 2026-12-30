// A car's own play as it connects, where play reaches the session's player.
package app.winters.octo.playback

import android.os.Bundle
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import app.winters.octo.subsonic.ConnectPlace
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class CarAutoplayTest {
    private fun playFrom(places: List<ConnectPlace>, packageName: String, check: (ConnectSessionRig, CarAutoplay) -> Unit) {
        lateinit var autoplay: CarAutoplay
        val controller = MediaSession.ControllerInfo.createTestOnlyControllerInfo(packageName, 0, 10_123, 1_000_000, 0, true, Bundle.EMPTY, true)
        ConnectSessionRig(places, beforeLocalPlay = { autoplay.beforeLocalPlay(controller) }).use { rig ->
            autoplay = CarAutoplay(
                isCar = { isCar(rig.session, it) },
                holds = rig.connect::holdsSystemStart,
                started = rig.connect::systemStarted,
                log = {},
            )
            autoplay.carConnected()
            rig.face.play()
            shadowOf(Looper.getMainLooper()).idle()
            check(rig, autoplay)
        }
    }

    @Test
    fun androidAutosPlayWhileThePcPlaysLeavesThePhonePausedAndClaimsNothing() {
        playFrom(listOf(testPcPlaying()), ANDROID_AUTO_PACKAGE) { rig, autoplay ->
            assertTrue(rig.connect.holdsSystemStart())
            assertFalse("the queue stays paused", rig.face.playWhenReady)
            Thread.sleep(300)
            assertTrue("nothing played here", rig.reported.value.none { it.playing })
            assertTrue("no report claims the music", rig.reported.value.none { it.explicitPlay })
            assertFalse("a held start is no person's play either", autoplay.systemStarted())
        }
    }

    @Test
    fun androidAutosPlayWithNoMusicElsewherePlaysWithoutClaimingIt() {
        playFrom(emptyList(), ANDROID_AUTO_PACKAGE) { rig, autoplay ->
            assertFalse(rig.connect.holdsSystemStart())
            assertTrue("the car's start plays", rig.face.playWhenReady)
            awaitConnectState(rig.reported) { reports -> reports.any { it.playing } }
            assertFalse("the car's start never claims the music", rig.reported.value.first { it.playing }.explicitPlay)
            assertTrue("and it is no person's play", autoplay.systemStarted())
        }
    }

    @Test
    fun anotherAppsPlayIsAPersonsPlay() {
        playFrom(listOf(testPcPlaying()), "com.example.remote") { rig, autoplay ->
            assertTrue("a person's play goes ahead", rig.face.playWhenReady)
            awaitConnectState(rig.reported) { reports -> reports.any { it.playing } }
            assertTrue("it claims the music", rig.reported.value.first { it.playing }.explicitPlay)
            assertFalse(autoplay.systemStarted())
        }
    }

    private companion object {
        const val ANDROID_AUTO_PACKAGE = "com.google.android.projection.gearhead"
    }
}
