package app.winters.octo.player.immersive

import app.winters.octo.animated.AnimatedArtSetting
import app.winters.octo.subsonic.AnimatedArt
import app.winters.octo.subsonic.AnimatedClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WashSourceTest {
    private val art = AnimatedArt(
        square = AnimatedClip(video = "https://x/s.m3u8", poster = "https://x/s.jpg"),
        tall = AnimatedClip(video = "https://x/t.m3u8", poster = "https://x/t.jpg"),
    )

    // The poster is the tall loop's only while the full player shows it:
    // Full screen, upright, not a live station, and a poster to show.
    @Test
    fun thePosterIsTheTallLoopsOnlyWhileItShows() {
        assertEquals("https://x/t.jpg", tallPoster(AnimatedArtSetting.FullScreen, art, upright = true, live = false))
        assertNull(tallPoster(AnimatedArtSetting.FullScreen, art, upright = false, live = false))
        assertNull(tallPoster(AnimatedArtSetting.FullScreen, art, upright = true, live = true))
        assertNull(tallPoster(AnimatedArtSetting.Square, art, upright = true, live = false))
        assertNull(tallPoster(AnimatedArtSetting.FullScreen, null, upright = true, live = false))
        assertNull(tallPoster(AnimatedArtSetting.FullScreen, art.copy(tall = art.tall!!.copy(poster = " ")), upright = true, live = false))
    }

    // While a loop plays full screen the wash is made from its poster,
    // keeping the cover to fall back on.
    @Test
    fun whileALoopPlaysTheWashIsItsPoster() {
        assertEquals(WashSource.Poster("https://x/p.jpg", "al-1"), washSource("al-1", "https://x/p.jpg"))
    }

    @Test
    fun withNoPosterTheWashIsTheCover() {
        assertEquals(WashSource.Cover("al-1"), washSource("al-1", null))
        assertEquals(WashSource.Cover("al-1"), washSource("al-1", " "))
    }
}
