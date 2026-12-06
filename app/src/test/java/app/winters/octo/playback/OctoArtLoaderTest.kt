package app.winters.octo.playback

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.TimeUnit

// The notification's art loader: every loader the app makes loads on one
// shared daemon thread, and a load holds the application, never the service
// that made the loader.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class OctoArtLoaderTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private object NoFallback : BitmapLoader {
        override fun supportsMimeType(mimeType: String) = false

        override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = error("not used")

        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = error("not used")
    }

    private fun picture(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    @Test
    fun everyLoaderLoadsOnOneSharedDaemonThread() {
        val threads: MutableList<Thread> = Collections.synchronizedList(ArrayList())
        fun loader() = OctoArtLoader(context, NoFallback) { _, _ ->
            threads += Thread.currentThread()
            picture()
        }
        loader().loadBitmap(artworkUri("first")!!).get(5, TimeUnit.SECONDS)
        loader().loadBitmap(artworkUri("second")!!).get(5, TimeUnit.SECONDS)
        assertEquals(2, threads.size)
        assertSame("two loaders, two threads", threads[0], threads[1])
        assertTrue("the thread keeps the process alive", threads[0].isDaemon)
    }

    @Test
    fun aLoadHoldsTheApplicationNotTheServiceThatMadeIt() {
        val service = ContextWrapper(context)
        val seen: MutableList<Context> = Collections.synchronizedList(ArrayList())
        OctoArtLoader(service, NoFallback) { app, _ ->
            seen += app
            picture()
        }.loadBitmap(artworkUri("cover")!!).get(5, TimeUnit.SECONDS)
        assertSame(context.applicationContext, seen.single())
    }

    @Test
    fun playingArtworkUsesArtworkProviderContentUriAndDecodesRefDirectly() {
        val uri = artworkUri("online:album-42")!!
        assertEquals("content", uri.scheme)
        assertEquals(ArtworkProvider.AUTHORITY, uri.authority)
        assertEquals("online:album-42", ArtworkProvider.refOf(uri))

        val refs = mutableListOf<String?>()
        OctoArtLoader(context, NoFallback) { _, ref ->
            refs += ref
            picture()
        }.loadBitmap(uri).get(5, TimeUnit.SECONDS)
        assertEquals(listOf("online:album-42"), refs)
    }
}
