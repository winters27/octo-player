package app.winters.octo.desktop.player.wash

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class WashSourceTest {
    @Test
    fun whileALoopShowsTheWashIsItsPoster() {
        val poster = File("poster.jpg")
        assertEquals(WashSource.Poster(poster, "al-1"), washSource("al-1", poster))
    }

    @Test
    fun withNoPosterTheWashIsTheCover() {
        assertEquals(WashSource.Cover("al-1"), washSource("al-1", null))
    }
}
