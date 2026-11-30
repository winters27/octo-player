package app.winters.octo.desktop.library

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import app.winters.octo.covers.CHART_COVER_LINE
import app.winters.octo.covers.CoverGlyph
import app.winters.octo.covers.CoverSpec
import app.winters.octo.covers.PLAYLIST_COVER_LINE
import app.winters.octo.covers.coverFileName
import app.winters.octo.covers.coverPaletteKey
import app.winters.octo.covers.hueDistance
import app.winters.octo.covers.seededPalette
import app.winters.octo.covers.toLch
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.ui.playlistOrder
import app.winters.octo.desktop.ui.stationOrder
import app.winters.octo.subsonic.Playlist
import app.winters.octo.subsonic.RadioStation
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

// Designed covers on the desktop: colours from the server's picture of a
// playlist's first albums, kept in memory and on disk, and the pictures
// drawn once for each size and kept the same way.
class PlaylistArtStoreTest {
    @get:Rule val folder = TemporaryFolder()

    // A server's four-cover square: red, teal, red, teal.
    private fun mosaic(): ByteArray {
        val surface = Surface.makeRasterN32Premul(300, 300)
        val paint = Paint()
        for (q in 0 until 4) {
            paint.color = if (q % 3 == 0) 0xFFC8283C.toInt() else 0xFF1E9C96.toInt()
            surface.canvas.drawRect(Rect.makeXYWH(150f * (q % 2), 150f * (q / 2), 150f, 150f), paint)
        }
        return surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
    }

    private fun order() = CoverOrder("p1", "Late night", PLAYLIST_COVER_LINE, "12 songs", listOf("pl-p1"), quarters = true, stamp = "2026-09-28")

    @Test
    fun coloursComeFromTheServersPictureAndAreKept() = runBlocking {
        FakeServer().use { server ->
            server.file("getCoverArt", mosaic())
            val client = server.client()
            val store = PlaylistArtStore(OkHttpClient()).apply { folder = this@PlaylistArtStoreTest.folder.root }
            val key = coverPaletteKey("localhost", listOf("pl-p1", "2026-09-28"))
            val palette = store.palette(client, order(), key)
            assertTrue(palette.fromMusic)
            val hues = listOf(toLch(0xFFC8283C.toInt()).h, toLch(0xFF1E9C96.toInt()).h)
            assertTrue(hues.any { hueDistance(it, palette.hue.toDouble()) < 3 })
            assertEquals(1, server.endpoints().count { it == "getCoverArt" })
            // Asked again: from memory, then (a new store) from disk.
            assertSame(palette, store.palette(client, order(), key))
            val again = PlaylistArtStore(OkHttpClient()).apply { folder = this@PlaylistArtStoreTest.folder.root }
            assertEquals(palette, again.palette(client, order(), key))
            assertEquals(1, server.endpoints().count { it == "getCoverArt" })
        }
    }

    @Test
    fun aServerThatDoesNotAnswerGivesTheListsOwnColoursButKeepsNothing() = runBlocking {
        FakeServer().use { server ->
            val client = server.client()
            val store = PlaylistArtStore(OkHttpClient()).apply { folder = this@PlaylistArtStoreTest.folder.root }
            val key = coverPaletteKey("localhost", listOf("pl-p1"))
            // The fake server answers covers with a Subsonic error, not a picture.
            assertEquals(seededPalette("p1"), store.palette(client, order(), key))
            assertEquals(null, store.knownPalette(key))
            assertFalse(File(folder.root, "palettes").exists())
        }
    }

    @Test
    fun aCoverIsDrawnOnceAtItsSizeAndKept() = runBlocking {
        val store = PlaylistArtStore(OkHttpClient()).apply { folder = this@PlaylistArtStoreTest.folder.root }
        val spec = CoverSpec("p1", "Late night", PLAYLIST_COVER_LINE, "12 songs", seededPalette("p1"))
        val first = store.art(spec, 160)
        assertEquals(160, first.width)
        assertSame(first, store.art(spec, 160))
        val saved = File(folder.root, "art").listFiles()!!.single()
        assertTrue(saved.name.endsWith(".png"))
        // Another run reads it back, the same picture.
        val read = PlaylistArtStore(OkHttpClient()).apply { folder = this@PlaylistArtStoreTest.folder.root }.art(spec, 160)
        val a = first.asSkiaBitmap()
        val b = read.asSkiaBitmap()
        for (x in listOf(5, 80, 150)) for (y in listOf(5, 80, 150)) assertEquals(a.getColor(x, y), b.getColor(x, y))
        // A new name is a new picture.
        assertNotNull(store.art(spec.copy(name = "Late nights"), 160))
        assertEquals(2, File(folder.root, "art").listFiles()!!.size)
    }

    @Test
    fun aStationsColoursAreWorkedOutAgainEachDayAsItsPictureIs() {
        val day = 24L * 60 * 60 * 1000
        val station = RadioStation("or3kZ9QpLmN2xY7wV1bC0a", "Rap Radio", coverArt = "or3kZ9QpLmN2xY7wV1bC0a")
        fun key(nowMs: Long) = stationOrder(station, nowMs).let { coverPaletteKey("music.test", it.sources + listOfNotNull(it.stamp)) }
        assertEquals(key(20725 * day), key(20726 * day - 1))
        assertNotEquals(key(20725 * day), key(20726 * day))
    }

    @Test
    fun aMarkedListsCoverIsItsGlyphInWhite() = runBlocking {
        val store = PlaylistArtStore(OkHttpClient())
        for (glyph in CoverGlyph.entries) {
            val spec = CoverSpec("og-$glyph", "Liked Songs", PLAYLIST_COVER_LINE, "12 songs", seededPalette("og-$glyph"), glyph = glyph)
            val bitmap = store.art(spec, 160).asSkiaBitmap()
            // Somewhere on each glyph's outline, and nowhere near the corners.
            val (x, y) = when (glyph) {
                CoverGlyph.Heart -> 80 to 83
                CoverGlyph.Magnifier -> (51.2 + 0.42 * 57.6 - 0.30 * 57.6).toInt() to (51.2 + 0.42 * 57.6).toInt()
                CoverGlyph.Copies -> (51.2 + 0.40 * 57.6).toInt() to (51.2 + 0.58 * 57.6).toInt()
            }
            assertEquals("$glyph at $x, $y", 0xFFFFFFFF.toInt(), bitmap.getColor(x, y))
            assertNotEquals(0xFFFFFFFF.toInt(), bitmap.getColor(10, 10))
        }
    }

    @Test
    fun playlistsMarkedByTheServerOrderTheirGlyphAndCoverWords() {
        val review = playlistOrder(Playlist("pl2", "Review", octoNotice = "review"), "winters")
        assertEquals(CoverGlyph.Magnifier, review.glyph)
        assertEquals(CoverGlyph.Copies, playlistOrder(Playlist("pl3", "Duplicates", octoNotice = "duplicates"), "winters").glyph)
        assertEquals(CoverGlyph.Heart, playlistOrder(Playlist("og1", "Liked Songs", octoList = "liked"), "winters").glyph)
        assertNull(playlistOrder(Playlist("pl1", "Mine"), "winters").glyph)
        val chart = playlistOrder(Playlist("og2", "Popular right now", octoCoverTitle = "Popular"), "winters")
        assertEquals("Popular", chart.coverTitle)
        assertEquals(CHART_COVER_LINE, chart.line)
        assertEquals("Popular right now", chart.name)
    }

    private fun picture(side: Int): ImageBitmap = ImageBitmap(side, side)

    // Fails without the change: the large put takes the total past the limit.
    @Test
    fun oneLargePictureLetsAsManyOldOnesGoAsItNeeds() {
        val limit = 16L * 128 * 128 * 4
        val store = PlaylistArtStore(OkHttpClient(), memoryBytes = limit)
        for (i in 0 until 16) store.keep("small$i", picture(128))
        assertEquals(limit, store.keptBytes)
        store.keep("large", picture(256))
        assertTrue("kept ${store.keptBytes} of $limit", store.keptBytes <= limit)
        assertNotNull(store.known("large"))
        for (i in 0 until 4) assertNull("small$i", store.known("small$i"))
        for (i in 4 until 16) assertNotNull("small$i", store.known("small$i"))
        assertEquals(limit, store.keptBytes)
    }

    // Fails without the change: a key kept again keeps its first size's count.
    @Test
    fun aPictureKeptAgainUnderItsKeyCountsAtItsNewSize() {
        val store = PlaylistArtStore(OkHttpClient(), memoryBytes = 1L shl 30)
        store.keep("a", picture(128))
        store.keep("a", picture(256))
        assertEquals(256L * 256 * 4, store.keptBytes)
        store.keep("a", picture(64))
        assertEquals(64L * 64 * 4, store.keptBytes)
    }

    // Fails without the change: all 300 palettes stay.
    @Test
    fun atMost256PalettesAreKeptTheNewestStaying() = runBlocking {
        val store = PlaylistArtStore(OkHttpClient()).apply { folder = this@PlaylistArtStoreTest.folder.root }
        val stored = File(folder.root, "palettes").apply { mkdirs() }
        for (i in 0 until 300) File(stored, coverFileName("k$i", "txt")).writeText(PlaylistArtStore.writePalette(seededPalette("p$i")))
        for (i in 0 until 300) store.palette(null, CoverOrder("p$i", "List $i", null, null, emptyList()), "k$i")
        val kept = (0 until 300).filter { store.knownPalette("k$it") != null }
        assertEquals((44 until 300).toList(), kept)
    }

    // A 300 square whose every pixel has its own color, finer than the 64
    // square can show, so each way of bringing it down gives other pixels.
    private fun speckled(): ByteArray {
        val random = Random(7)
        val info = ImageInfo(300, 300, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        val raw = random.nextBytes(300 * 300 * 4)
        for (i in 3 until raw.size step 4) raw[i] = -1
        return Image.makeRaster(info, raw, 300 * 4).encodeToData(EncodedImageFormat.PNG)!!.bytes
    }

    // The 64 square's pixels as the store read them with nothing closed.
    private fun coverPixelsLeavingThingsOpen(
        bytes: ByteArray,
        sampling: SamplingMode = FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR),
        strict: Boolean = true,
    ): IntArray {
        val source = Image.makeFromEncoded(bytes)
        val info = ImageInfo(PlaylistArtStore.SampleSize, PlaylistArtStore.SampleSize, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
        val bitmap = Bitmap()
        bitmap.allocPixels(info)
        Canvas(bitmap).drawImageRect(
            source,
            Rect.makeWH(source.width.toFloat(), source.height.toFloat()),
            Rect.makeWH(PlaylistArtStore.SampleSize.toFloat(), PlaylistArtStore.SampleSize.toFloat()),
            sampling,
            Paint(),
            strict,
        )
        val raw = bitmap.readPixels(info, PlaylistArtStore.SampleSize * 4, 0, 0)!!
        return IntArray(PlaylistArtStore.SampleSize * PlaylistArtStore.SampleSize) { i ->
            val o = i * 4
            (0xFF shl 24) or ((raw[o + 2].toInt() and 0xFF) shl 16) or ((raw[o + 1].toInt() and 0xFF) shl 8) or (raw[o].toInt() and 0xFF)
        }
    }

    // A picture's pixels at its own size as the store read them with nothing closed.
    private fun decodedLeavingThingsOpen(bytes: ByteArray): Pair<IntArray, Int> {
        val image = Image.makeFromEncoded(bytes)
        val side = image.width
        val info = ImageInfo(side, image.height, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
        val bitmap = Bitmap()
        bitmap.allocPixels(info)
        Canvas(bitmap).drawImage(image, 0f, 0f)
        val raw = bitmap.readPixels(info, side * 4, 0, 0)!!
        return IntArray(side * image.height) { i ->
            val o = i * 4
            (0xFF shl 24) or ((raw[o + 2].toInt() and 0xFF) shl 16) or ((raw[o + 1].toInt() and 0xFF) shl 8) or (raw[o].toInt() and 0xFF)
        } to side
    }

    // Guard: passes before and after; a change to the sampling or the pixel
    // order turns it red.
    @Test
    fun coverAndBackgroundPixelsAreAsTheyWere() {
        val bytes = speckled()
        val cover = coverPixelsLeavingThingsOpen(bytes)
        // The picture tells one sampling from another. Skia takes no mipmaps
        // for a draw held strictly to its source, as this one is, so there
        // the mipmap mode alone changes no pixel.
        assertFalse("nearest", cover.contentEquals(coverPixelsLeavingThingsOpen(bytes, FilterMipmap(FilterMode.NEAREST, MipmapMode.LINEAR))))
        assertFalse("cubic", cover.contentEquals(coverPixelsLeavingThingsOpen(bytes, SamplingMode.MITCHELL)))
        assertFalse("mipmaps", cover.contentEquals(coverPixelsLeavingThingsOpen(bytes, strict = false)))
        assertArrayEquals(cover, PlaylistArtStore.coverPixels(bytes)!!)
        val (pixels, side) = PlaylistArtStore.decodePixels(bytes)
        val (expected, expectedSide) = decodedLeavingThingsOpen(bytes)
        assertEquals(expectedSide, side)
        assertArrayEquals(expected, pixels)
    }

    @Test
    fun palettesReadBackAsTheyWereWritten() {
        val palette = seededPalette("p9")
        assertEquals(palette, PlaylistArtStore.readPalette(PlaylistArtStore.writePalette(palette)))
        assertEquals(null, PlaylistArtStore.readPalette("rubbish"))
    }
}
