package app.winters.octo.ui.common

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RecordingCanvas
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi

// Pictures drawn on the GPU away from the window. A RenderNode, with any
// blur or shader set on it, is drawn into a hardware bitmap, and the window
// then draws that bitmap as a plain picture.
//
// The window's renderer works out a node's RenderEffect again on every
// frame the window draws, whether or not anything under it changed (some
// phones keep no copy of the result). A blur that holds still, or one that
// changes less often than the window draws, costs that work only when it
// changes once it is a picture.

private val Srgb: ColorSpace by lazy { ColorSpace.get(ColorSpace.Named.SRGB) }

private const val PictureUsage = HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT

// One picture after another, all one size, for something that changes
// over and over (a moving background). A new drawing is asked for with
// `draw`; it arrives on the main thread a moment later, as `latest`, and
// `onPicture` runs. Only one drawing is on its way at a time.
@RequiresApi(Build.VERSION_CODES.Q)
class GpuPictureStream(val width: Int, val height: Int) : AutoCloseable {
    private val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, PictureStreamImages, PictureUsage.toLong())
    private val root = RenderNode("gpu picture").apply { setPosition(0, 0, this@GpuPictureStream.width, this@GpuPictureStream.height) }
    private val renderer = HardwareRenderer().apply {
        isOpaque = false
        setContentRoot(root)
        setSurface(reader.surface)
    }

    // The images whose pictures may still be drawn: the one shown, and the
    // one before it, which a frame still on the GPU may be reading. Older
    // ones go back to the reader to be drawn into again.
    private val held = ArrayDeque<Image>()
    private var closed = false

    // A drawing asked for and not arrived yet, and since when.
    private var waiting = false
    private var askedAt = 0L

    // The newest picture, or null before the first arrives.
    var latest: Bitmap? = null
        private set

    // One bitmap for each of the reader's images, made the first time the
    // image comes round and reused after, so the window's renderer takes
    // each image up once rather than taking up a new bitmap every picture.
    // The images are only ever drawn into while no bitmap of theirs is
    // shown (`held`), so a bitmap reused shows its image's newest drawing.
    // Only Android 14 and newer name an image's buffer (`HardwareBuffer.id`);
    // older phones get a new bitmap with each picture.
    private val bitmaps = HashMap<Long, Bitmap>()

    var onPicture: (() -> Unit)? = null

    init {
        reader.setOnImageAvailableListener({ take(it) }, Handler(Looper.getMainLooper()))
    }

    // Asks for a new picture, drawn by `record` over the whole area. False,
    // and nothing drawn, while the last one is still on its way (unless it
    // is long overdue, as when the GPU dropped it).
    fun draw(record: (RecordingCanvas) -> Unit): Boolean {
        val now = SystemClock.uptimeMillis()
        if (closed || (waiting && now - askedAt < OverdueMs)) return false
        val canvas = root.beginRecording(width, height)
        try {
            record(canvas)
        } finally {
            root.endRecording()
        }
        waiting = true
        askedAt = now
        val result = renderer.createRenderRequest().setVsyncTime(System.nanoTime()).setWaitForPresent(false).syncAndDraw()
        if (result != HardwareRenderer.SYNC_OK) waiting = false
        return waiting
    }

    private fun take(reader: ImageReader) {
        val image = runCatching { reader.acquireNextImage() }.getOrNull() ?: return
        waiting = false
        if (closed) {
            image.close()
            return
        }
        val bitmap = image.hardwareBuffer?.use { buffer ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    bitmaps[buffer.id] ?: Bitmap.wrapHardwareBuffer(buffer, Srgb)?.also { bitmaps[buffer.id] = it }
                } else {
                    Bitmap.wrapHardwareBuffer(buffer, Srgb)
                }
            }.getOrNull()
        }
        if (bitmap == null) {
            image.close()
            return
        }
        held.addLast(image)
        while (held.size > HeldImages) held.removeFirst().close()
        latest = bitmap
        onPicture?.invoke()
    }

    override fun close() {
        if (closed) return
        closed = true
        onPicture = null
        renderer.destroy()
        root.discardDisplayList()
        held.forEach { it.close() }
        held.clear()
        latest = null
        bitmaps.clear()
        reader.close()
    }

    private companion object {
        // Two held, one being drawn into, and one to spare, so the drawing
        // never waits for a free image.
        const val HeldImages = 2
        const val OverdueMs = 250L
    }
}

// How many images a picture stream draws into in turn, and so how many
// different bitmaps it hands round on phones that reuse them.
const val PictureStreamImages = 4

// One finished picture: its bitmap, and the reader it came from, which
// `release` lets go. Nothing draws into the bitmap again, so it stays
// drawable for whatever still holds it.
class GpuPicture internal constructor(val bitmap: Bitmap, private val image: Image, private val reader: ImageReader) {
    private var released = false

    fun release() {
        if (released) return
        released = true
        image.close()
        reader.close()
    }
}

internal const val MakerOverdueMs = 1_000L
internal const val MaxQueue = 64

// Platform seam for GpuPictureMaker's scheduling core so timeout, queue cap,
// re-entrancy, and ownership transfer can be tested without HardwareRenderer.
internal interface GpuPictureDriver<C, R, P> {
    fun openReader(width: Int, height: Int): R?
    fun setListener(reader: R, onAvailable: () -> Unit)
    fun clearListener(reader: R)
    fun closeReader(reader: R)
    fun record(width: Int, height: Int, block: (C) -> Unit)
    fun draw(reader: R): Boolean
    fun detachSurface()
    fun discardDisplayList()
    fun acquirePicture(reader: R): P?
    fun releasePicture(picture: P)
    fun postDelayed(action: Runnable, delayMs: Long)
    fun cancelPosted(action: Runnable)
    fun destroy()
}

internal class GpuPictureQueue<C, R, P>(
    private val driver: GpuPictureDriver<C, R, P>,
    private val overdueMs: Long = MakerOverdueMs,
    private val maxQueue: Int = MaxQueue,
) : AutoCloseable {
    private class Request<C, P>(val width: Int, val height: Int, val record: (C) -> Unit, val done: (P?) -> Unit)

    private val queue = ArrayDeque<Request<C, P>>()
    private var current: Pair<Request<C, P>, R>? = null
    private var overdue: Runnable? = null
    private var draining = false
    private var closed = false

    fun make(width: Int, height: Int, record: (C) -> Unit, done: (P?) -> Unit) {
        if (closed || width <= 0 || height <= 0) {
            done(null)
            return
        }
        queue.addLast(Request(width, height, record, done))
        while (queue.size > maxQueue) {
            queue.removeFirst().done(null)
        }
        if (!closed && current == null) next()
    }

    private fun next() {
        if (draining) return
        draining = true
        try {
            while (current == null && !closed && queue.isNotEmpty()) {
                val request = queue.removeFirst()
                val reader = driver.openReader(request.width, request.height)
                if (reader == null) {
                    request.done(null)
                    continue
                }
                val recorded = runCatching { driver.record(request.width, request.height, request.record) }.isSuccess
                if (!recorded) {
                    driver.closeReader(reader)
                    driver.discardDisplayList()
                    request.done(null)
                    continue
                }
                if (closed) {
                    driver.closeReader(reader)
                    driver.discardDisplayList()
                    request.done(null)
                    break
                }
                current = request to reader
                driver.setListener(reader) { take(request, reader) }
                val ok = driver.draw(reader)
                if (!ok) {
                    if (current?.first === request) {
                        current = null
                        driver.detachSurface()
                        driver.clearListener(reader)
                        driver.closeReader(reader)
                        driver.discardDisplayList()
                        request.done(null)
                    }
                    continue
                }
                if (!closed && current?.first === request) {
                    val timeout = Runnable {
                        if (current?.first === request) finish(request, reader, null)
                    }
                    overdue = timeout
                    driver.postDelayed(timeout, overdueMs)
                }
            }
        } finally {
            draining = false
        }
    }

    private fun take(request: Request<C, P>, reader: R) {
        if (current?.first !== request) return
        val picture = driver.acquirePicture(reader)
        if (current?.first !== request) {
            if (picture != null) driver.releasePicture(picture)
            return
        }
        finish(request, reader, picture)
    }

    private fun finish(request: Request<C, P>, reader: R, picture: P?) {
        cancelOverdue()
        current = null
        driver.detachSurface()
        driver.clearListener(reader)
        // Only close reader on failure/timeout; on success, picture owns reader.
        if (picture == null) driver.closeReader(reader)
        if (closed) {
            if (picture != null) driver.releasePicture(picture)
            request.done(null)
            return
        }
        request.done(picture)
        if (!closed && current == null) next()
    }

    private fun cancelOverdue() {
        val pending = overdue ?: return
        overdue = null
        driver.cancelPosted(pending)
    }

    override fun close() {
        if (closed) return
        closed = true
        cancelOverdue()
        val active = current
        val pending = queue.toList()
        current = null
        queue.clear()
        driver.detachSurface()
        active?.second?.let { reader ->
            driver.clearListener(reader)
            driver.closeReader(reader)
        }
        driver.destroy()
        active?.first?.done?.invoke(null)
        pending.forEach { it.done(null) }
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
private class AndroidGpuPictureDriver : GpuPictureDriver<RecordingCanvas, ImageReader, GpuPicture> {
    private val root = RenderNode("gpu picture")
    private val renderer = HardwareRenderer().apply {
        isOpaque = false
        setContentRoot(root)
    }
    private val main = Handler(Looper.getMainLooper())

    override fun openReader(width: Int, height: Int): ImageReader? = runCatching {
        ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 1, PictureUsage.toLong())
    }.getOrNull()

    override fun setListener(reader: ImageReader, onAvailable: () -> Unit) {
        reader.setOnImageAvailableListener({ onAvailable() }, main)
    }

    override fun clearListener(reader: ImageReader) {
        reader.setOnImageAvailableListener(null, null)
    }

    override fun closeReader(reader: ImageReader) {
        reader.close()
    }

    override fun record(width: Int, height: Int, block: (RecordingCanvas) -> Unit) {
        root.setPosition(0, 0, width, height)
        val canvas = root.beginRecording(width, height)
        try {
            block(canvas)
        } finally {
            root.endRecording()
        }
    }

    override fun draw(reader: ImageReader): Boolean {
        val result = runCatching {
            renderer.setSurface(reader.surface)
            renderer.createRenderRequest().setVsyncTime(System.nanoTime()).setWaitForPresent(false).syncAndDraw()
        }.getOrElse { -1 }
        return result == HardwareRenderer.SYNC_OK
    }

    override fun detachSurface() {
        runCatching { renderer.setSurface(null) }
    }

    override fun discardDisplayList() {
        root.discardDisplayList()
    }

    override fun acquirePicture(reader: ImageReader): GpuPicture? {
        val image = runCatching { reader.acquireNextImage() }.getOrNull() ?: return null
        val bitmap = image.hardwareBuffer?.use { buffer ->
            runCatching { Bitmap.wrapHardwareBuffer(buffer, Srgb) }.getOrNull()
        }
        if (bitmap == null) {
            image.close()
            return null
        }
        return GpuPicture(bitmap, image, reader)
    }

    override fun releasePicture(picture: GpuPicture) {
        picture.release()
    }

    override fun postDelayed(action: Runnable, delayMs: Long) {
        main.postDelayed(action, delayMs)
    }

    override fun cancelPosted(action: Runnable) {
        main.removeCallbacks(action)
    }

    override fun destroy() {
        renderer.destroy()
        root.discardDisplayList()
    }
}

// Pictures made one at a time, each its own size, for things drawn once and
// then shown for a while (a blurred line of lyrics). Each request is drawn
// in turn; its picture comes back on the main thread through `done`, or
// null when it could not be made or the maker was closed first.
@RequiresApi(Build.VERSION_CODES.Q)
class GpuPictureMaker : AutoCloseable {
    private val queue = GpuPictureQueue(AndroidGpuPictureDriver())

    // Asks for a picture `width` by `height`, drawn by `record`.
    fun make(width: Int, height: Int, record: (RecordingCanvas) -> Unit, done: (GpuPicture?) -> Unit) {
        queue.make(width, height, record, done)
    }

    override fun close() {
        queue.close()
    }
}
