package app.winters.octo.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GpuPictureMakerTest {
    private class FakeReader(val id: Int) {
        var listener: (() -> Unit)? = null
        var closed = false
        var closeCount = 0
    }

    private class FakePicture(val reader: FakeReader) {
        var released = false
        fun release() {
            if (released) return
            released = true
            reader.closed = true
            reader.closeCount++
        }
    }

    private class FakeDriver : GpuPictureDriver<Unit, FakeReader, FakePicture> {
        var nextId = 1
        val readers = mutableListOf<FakeReader>()
        val activeReaders: List<FakeReader> get() = readers.filter { !it.closed }
        var surfaceAttached: FakeReader? = null
        var drawBehavior: (FakeReader) -> Boolean = { true }
        var acquireBehavior: (FakeReader) -> FakePicture? = { FakePicture(it) }
        val scheduled = mutableListOf<Pair<Runnable, Long>>()
        var discards = 0
        var destroyed = false

        override fun openReader(width: Int, height: Int): FakeReader =
            FakeReader(nextId++).also { readers += it }

        override fun setListener(reader: FakeReader, onAvailable: () -> Unit) {
            reader.listener = onAvailable
        }

        override fun clearListener(reader: FakeReader) {
            reader.listener = null
        }

        override fun closeReader(reader: FakeReader) {
            reader.closed = true
            reader.closeCount++
        }

        override fun record(width: Int, height: Int, block: (Unit) -> Unit) {
            block(Unit)
        }

        override fun draw(reader: FakeReader): Boolean {
            surfaceAttached = reader
            return drawBehavior(reader)
        }

        override fun detachSurface() {
            surfaceAttached = null
        }

        override fun discardDisplayList() {
            discards++
        }

        override fun acquirePicture(reader: FakeReader): FakePicture? = acquireBehavior(reader)

        override fun releasePicture(picture: FakePicture) {
            picture.release()
        }

        override fun postDelayed(action: Runnable, delayMs: Long) {
            scheduled += action to delayMs
        }

        override fun cancelPosted(action: Runnable) {
            scheduled.removeAll { it.first === action }
        }

        override fun destroy() {
            destroyed = true
            discards++
        }

        fun deliverFrame(reader: FakeReader) {
            reader.listener?.invoke()
        }

        fun fireNextTimeout() {
            val (runnable, _) = scheduled.removeAt(0)
            runnable.run()
        }
    }

    @Test
    fun stalledFrameTimesOutAndDrainsNextRequest() {
        val driver = FakeDriver()
        val maker = GpuPictureQueue(driver)
        val results = mutableListOf<Pair<String, FakePicture?>>()

        maker.make(10, 10, {}) { results += "first" to it }
        maker.make(10, 10, {}) { results += "second" to it }

        assertEquals(1, driver.readers.size)
        val firstReader = driver.readers[0]
        assertEquals(1, driver.scheduled.size)
        assertEquals(MakerOverdueMs, driver.scheduled[0].second)

        // First frame stalls until overdue timeout fires.
        driver.fireNextTimeout()
        assertTrue(firstReader.closed)
        assertEquals(1, firstReader.closeCount)
        assertNull(firstReader.listener)
        assertEquals(1, results.size)
        assertEquals("first", results[0].first)
        assertNull(results[0].second)

        // Second request is now active and succeeds when its frame arrives.
        assertEquals(2, driver.readers.size)
        val secondReader = driver.readers[1]
        driver.deliverFrame(secondReader)
        assertEquals(2, results.size)
        assertEquals("second", results[1].first)
        val secondPic = results[1].second
        assertNotNull(secondPic)
        assertFalse(secondReader.closed)
        assertTrue(driver.scheduled.isEmpty())

        secondPic!!.release()
        assertTrue(secondReader.closed)
        assertEquals(1, secondReader.closeCount)
        maker.close()
    }

    @Test
    fun queueCapsAtMaxQueueAndNotifiesEvictedRequestsWithNull() {
        val driver = FakeDriver()
        val maker = GpuPictureQueue(driver, maxQueue = 4)
        val results = LinkedHashMap<Int, FakePicture?>()

        // Request 0 becomes active immediately; requests 1..6 go into the queue (cap 4 -> evicts 1 and 2).
        for (i in 0..6) {
            maker.make(8, 8, {}) { results[i] = it }
        }
        assertEquals(setOf(1, 2), results.keys)
        assertNull(results[1])
        assertNull(results[2])

        // Deliver all remaining frames (0, 3, 4, 5, 6).
        while (driver.readers.any { it.listener != null }) {
            driver.deliverFrame(driver.readers.last { it.listener != null })
        }
        assertEquals(setOf(0, 1, 2, 3, 4, 5, 6), results.keys)
        for (kept in listOf(0, 3, 4, 5, 6)) {
            val pic = results[kept]
            assertNotNull("expected request $kept to succeed", pic)
            assertFalse(pic!!.reader.closed)
            pic.release()
        }
        assertTrue(driver.activeReaders.isEmpty())
        maker.close()
    }

    @Test
    fun successTransfersReaderUnclosedWhileFailureClosesReader() {
        val driver = FakeDriver()
        val maker = GpuPictureQueue(driver)

        // 1. Success transfers reader unclosed.
        var okPic: FakePicture? = null
        maker.make(16, 16, {}) { okPic = it }
        val r1 = driver.readers[0]
        driver.deliverFrame(r1)
        assertNotNull(okPic)
        assertFalse("reader must stay open for GpuPicture ownership", r1.closed)
        assertEquals(0, r1.closeCount)
        okPic!!.release()
        assertTrue(r1.closed)
        assertEquals(1, r1.closeCount)

        // 2. acquirePicture returning null closes reader once.
        driver.acquireBehavior = { null }
        var failedPic: FakePicture? = FakePicture(r1)
        maker.make(16, 16, {}) { failedPic = it }
        val r2 = driver.readers[1]
        driver.deliverFrame(r2)
        assertNull(failedPic)
        assertTrue(r2.closed)
        assertEquals(1, r2.closeCount)

        // 3. draw failure closes reader and discards display list.
        driver.acquireBehavior = { FakePicture(it) }
        driver.drawBehavior = { false }
        var syncFailedPic: FakePicture? = FakePicture(r1)
        maker.make(16, 16, {}) { syncFailedPic = it }
        val r3 = driver.readers[2]
        assertNull(syncFailedPic)
        assertTrue(r3.closed)
        assertEquals(1, r3.closeCount)
        assertTrue(driver.scheduled.isEmpty())
        maker.close()
    }

    @Test
    fun reentrantMakeAndCloseInsideDoneNeverLeakOrOverwriteCurrent() {
        val driver = FakeDriver()
        val maker = GpuPictureQueue(driver)
        val received = mutableListOf<Pair<String, FakePicture?>>()

        // When first completes, done() immediately enqueues a new request while finish() is still on stack.
        maker.make(10, 10, {}) { pic ->
            received += "first" to pic
            maker.make(10, 10, {}) { secondPic ->
                received += "second" to secondPic
                maker.close()
            }
        }
        maker.make(10, 10, {}) { pic ->
            received += "queued" to pic
        }

        // Deliver first -> done() enqueues "second", while "queued" is ahead of it in queue.
        driver.deliverFrame(driver.readers[0])
        assertEquals("first", received[0].first)
        assertNotNull(received[0].second)
        // Only one new reader ("queued") should be active right now.
        assertEquals(2, driver.readers.size)
        val queuedReader = driver.readers[1]
        assertNotNull(queuedReader.listener)

        // Deliver "queued" -> next becomes "second".
        driver.deliverFrame(queuedReader)
        assertEquals("queued", received[1].first)
        assertNotNull(received[1].second)
        assertEquals(3, driver.readers.size)

        // Deliver "second" -> its done() calls maker.close().
        driver.deliverFrame(driver.readers[2])
        assertEquals("second", received[2].first)
        assertNotNull(received[2].second)
        assertTrue(driver.destroyed)
        assertTrue(driver.scheduled.isEmpty())

        // Requests after close immediately return null without opening a reader.
        var afterClose: FakePicture? = received[0].second
        maker.make(10, 10, {}) { afterClose = it }
        assertNull(afterClose)
        assertEquals(3, driver.readers.size)

        received.mapNotNull { it.second }.forEach { it.release() }
        assertTrue(driver.activeReaders.isEmpty())
    }

    @Test
    fun exceptionInRecordDoesNotWedgeMakerOrLeakReader() {
        val driver = FakeDriver()
        val maker = GpuPictureQueue(driver)
        val results = mutableListOf<Pair<String, FakePicture?>>()

        maker.make(10, 10, { error("boom") }) { results += "bad" to it }
        maker.make(10, 10, {}) { results += "good" to it }

        assertEquals(2, driver.readers.size)
        assertTrue(driver.readers[0].closed)
        assertEquals(1, driver.readers[0].closeCount)
        assertEquals("bad", results[0].first)
        assertNull(results[0].second)

        // Second request was started cleanly and completes normally.
        driver.deliverFrame(driver.readers[1])
        assertEquals(2, results.size)
        assertEquals("good", results[1].first)
        val goodPic = results[1].second
        assertNotNull(goodPic)
        goodPic!!.release()
        assertTrue(driver.activeReaders.isEmpty())
        maker.close()
    }

    @Test
    fun closeDestroysNativeResourcesBeforeInvokingCallbacks() {
        val driver = FakeDriver()
        val maker = GpuPictureQueue(driver)
        val destroyedWhenCallbackRan = mutableListOf<Boolean>()

        maker.make(10, 10, {}) { destroyedWhenCallbackRan += driver.destroyed }
        maker.make(10, 10, {}) { destroyedWhenCallbackRan += driver.destroyed }
        val activeReader = driver.readers[0]

        maker.close()
        assertTrue(activeReader.closed)
        assertEquals(1, activeReader.closeCount)
        assertNull(driver.surfaceAttached)
        assertTrue(driver.scheduled.isEmpty())
        assertEquals(listOf(true, true), destroyedWhenCallbackRan)
    }
}
