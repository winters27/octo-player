package app.winters.octo.playlists

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.covers.CoverSpec
import app.winters.octo.covers.coverPalette
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// The stand-ins a playlist's page shows until its own cover is drawn go by
// size, not by count: twenty 512 px covers (1 MB each) leave the first
// list's stand-in out, and the last list's is its own picture.
@RunWith(RobolectricTestRunner::class)
class PlaylistArtStandInTest {
    @Test
    fun standInsGoBySizeNotByCount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val art = PlaylistArt(context, PlaylistArtSettings(context))
        val pictures = (0 until 20).map { Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).asImageBitmap() }
        pictures.forEachIndexed { i, picture -> art.shown(spec(i), picture) }
        assertNull(art.standIn("pl-0", "List 0", null))
        assertSame(pictures[19], art.standIn("pl-19", "List 19", null))
    }

    private fun spec(i: Int) = CoverSpec(id = "pl-$i", name = "List $i", line = null, footer = null, palette = coverPalette(emptyList(), "pl-$i"))
}
