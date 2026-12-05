package app.winters.octo.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CarArtTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun aHandleStillResolvesAfterTheAppRestarts() {
        val dir = File(folder.root, "refs")
        val ref = "station-art:" + "x".repeat(400)
        val handle = CarArtRefs(dir).handleFor(ref)
        assertTrue(isHandle(handle))
        assertEquals(ref, CarArtRefs(dir).refFor(handle))
        assertNull(CarArtRefs(dir).refFor("../../etc"))
        assertNull(CarArtRefs(dir).refFor("0".repeat(40)))
    }

    @Test
    fun manyWritersOfOneReferenceLeaveItWhole() {
        val dir = File(folder.root, "refs")
        val ref = "station-art:" + "y".repeat(5_000)
        val pool = Executors.newFixedThreadPool(8)
        repeat(32) { pool.execute { CarArtRefs(dir).handleFor(ref) } }
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        val files = dir.listFiles()!!
        assertEquals(listOf("${carSha1(ref)}.ref"), files.map { it.name })
        assertEquals(ref, files.single().readText())
    }

    @Test
    fun manyWritersOfOnePictureLeaveOneOfThemWhole() {
        val dir = File(folder.root, "art").apply { mkdirs() }
        val file = File(dir, "cover.jpg")
        val pictures = List(8) { n -> ByteArray(200_000) { (n + 1).toByte() } }
        val pool = Executors.newFixedThreadPool(8)
        repeat(32) { i -> pool.execute { writeWhole(file, pictures[i % 8]) } }
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        val got = file.readBytes()
        assertTrue(pictures.any { it.contentEquals(got) })
        assertEquals(listOf("cover.jpg"), dir.listFiles()!!.map { it.name })
    }

    @Test
    fun theLeastRecentlyHandedOutGoFirst() {
        val dir = File(folder.root, "refs")
        val refs = CarArtRefs(dir, kept = 3)
        val handles = (1..3).map { refs.handleFor("ref-$it-" + "z".repeat(300)) }
        File(dir, "${handles[0]}.ref").setLastModified(1_000)
        File(dir, "${handles[1]}.ref").setLastModified(2_000)
        refs.handleFor("ref-4-" + "z".repeat(300))
        val left = dir.listFiles()!!.map { it.name.removeSuffix(".ref") }.toSet()
        assertEquals(3, left.size)
        assertFalse(handles[0] in left)
    }
}
