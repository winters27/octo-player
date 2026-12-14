package app.winters.octo.playback

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class RetryableCacheBitmapLoaderTest {
    private fun picture(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    @Test
    fun cachesSuccessfulLoadForSameUri() {
        var calls = 0
        val bmp = picture()
        val outcomes = mutableListOf<Pair<Uri, Boolean>>()
        val delegate = object : BitmapLoader {
            override fun supportsMimeType(mimeType: String) = true
            override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = Futures.immediateFuture(bmp)
            override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
                calls++
                return Futures.immediateFuture(bmp)
            }
        }
        val loader = RetryableCacheBitmapLoader(delegate) { uri, ok -> outcomes += uri to ok }
        val uri = ArtworkProvider.uriFor("online:album-1")

        val first = loader.loadBitmap(uri)
        val second = loader.loadBitmap(uri)

        assertSame(first, second)
        assertSame(bmp, first.get(5, TimeUnit.SECONDS))
        assertEquals(1, calls)
        assertEquals(listOf(uri to true), outcomes)
    }

    @Test
    fun evictsImmediateFailureSoRetryLoadsFresh() {
        var calls = 0
        val bmp = picture()
        val outcomes = mutableListOf<Pair<Uri, Boolean>>()
        val delegate = object : BitmapLoader {
            override fun supportsMimeType(mimeType: String) = true
            override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = Futures.immediateFuture(bmp)
            override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
                calls++
                return if (calls == 1) {
                    Futures.immediateFailedFuture(IllegalArgumentException("No artwork"))
                } else {
                    Futures.immediateFuture(bmp)
                }
            }
        }
        val loader = RetryableCacheBitmapLoader(delegate) { uri, ok -> outcomes += uri to ok }
        val uri = ArtworkProvider.uriFor("online:album-2")

        val first = loader.loadBitmap(uri)
        assertThrows(ExecutionException::class.java) { first.get(5, TimeUnit.SECONDS) }

        val second = loader.loadBitmap(uri)
        assertNotSame(first, second)
        assertSame(bmp, second.get(5, TimeUnit.SECONDS))
        assertEquals(2, calls)
        assertEquals(listOf(uri to false, uri to true), outcomes)
    }

    @Test
    fun evictsCancelledAsyncFutureWithoutClobberingNewerUri() {
        val pending = mutableListOf<SettableFuture<Bitmap>>()
        val delegate = object : BitmapLoader {
            override fun supportsMimeType(mimeType: String) = true
            override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = Futures.immediateFuture(picture())
            override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = SettableFuture.create<Bitmap>().also(pending::add)
        }
        val loader = RetryableCacheBitmapLoader(delegate)
        val uri1 = ArtworkProvider.uriFor("online:album-a")
        val uri2 = ArtworkProvider.uriFor("online:album-b")

        val f1 = loader.loadBitmap(uri1)
        assertSame(f1, loader.loadBitmap(uri1))
        pending[0].cancel(true)
        assertThrows(CancellationException::class.java) { f1.get(5, TimeUnit.SECONDS) }

        // Retrying uri1 after cancel creates a new future.
        val f1Retry = loader.loadBitmap(uri1)
        assertNotSame(f1, f1Retry)

        // Switching to uri2 while f1Retry is still pending, then failing f1Retry, must not evict uri2.
        val f2 = loader.loadBitmap(uri2)
        val bmp2 = picture()
        pending[2].set(bmp2)
        pending[1].setException(RuntimeException("stale failure"))
        assertSame(f2, loader.loadBitmap(uri2))
        assertSame(bmp2, f2.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun invalidateClearsMatchingUriAndDecodeBitmapEvictsOnFailure() {
        var uriCalls = 0
        var decodeCalls = 0
        val bmp = picture()
        val delegate = object : BitmapLoader {
            override fun supportsMimeType(mimeType: String) = true
            override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
                decodeCalls++
                return if (decodeCalls == 1) Futures.immediateFailedFuture(IllegalStateException("bad")) else Futures.immediateFuture(bmp)
            }
            override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
                uriCalls++
                return Futures.immediateFuture(bmp)
            }
        }
        val loader = RetryableCacheBitmapLoader(delegate)
        val uri = ArtworkProvider.uriFor("online:album-c")
        val other = ArtworkProvider.uriFor("online:album-d")

        loader.loadBitmap(uri)
        loader.invalidate(other)
        loader.loadBitmap(uri)
        assertEquals(1, uriCalls)

        loader.invalidate(uri)
        loader.loadBitmap(uri)
        assertEquals(2, uriCalls)

        val bytes = byteArrayOf(1, 2, 3)
        assertThrows(ExecutionException::class.java) { loader.decodeBitmap(bytes).get(5, TimeUnit.SECONDS) }
        assertSame(bmp, loader.decodeBitmap(bytes).get(5, TimeUnit.SECONDS))
        assertEquals(2, decodeCalls)
    }

    @Test
    fun retryArtworkUriReplacesNonceStillResolvesRefAndLeavesOpaqueUrisUntouched() {
        val base = ArtworkProvider.uriFor("online:album-99")
        val first = retryArtworkUri(base, 1)
        val second = retryArtworkUri(first, 2)

        assertEquals("1", first.getQueryParameter("r"))
        assertEquals("2", second.getQueryParameter("r"))
        assertEquals(listOf("2"), second.getQueryParameters("r"))
        assertEquals("online:album-99", ArtworkProvider.refOf(first))
        assertEquals("online:album-99", ArtworkProvider.refOf(second))

        val opaque = Uri.parse("octo-art:online:album-99")
        assertSame(opaque, retryArtworkUri(opaque, 1))
    }

    @Test
    fun artworkGrantPackagesWidensToConnectedNonSelfControllersAndSplitsImmediateTier() {
        val targets = artworkGrantPackages(
            basePackages = setOf("com.google.android.projection.gearhead", "com.android.bluetooth"),
            connectedPackages = listOf("", "  ", "app.winters.octo", "com.android.systemui", "com.oem.headunit"),
            extraPackage = "com.car.bridge",
            selfPackage = "app.winters.octo",
        )
        assertEquals(
            listOf(
                "com.google.android.projection.gearhead",
                "com.android.bluetooth",
                "com.android.systemui",
                "com.oem.headunit",
                "com.car.bridge",
            ),
            targets,
        )

        val uris = (1..5).map { ArtworkProvider.uriFor("cover-$it") }
        val (immediate, rest) = splitArtworkGrants(uris)
        assertEquals(uris.take(3), immediate)
        assertEquals(uris.drop(3), rest)

        val short = uris.take(2)
        val (shortImmediate, shortRest) = splitArtworkGrants(short)
        assertEquals(short, shortImmediate)
        assertEquals(emptyList<Uri>(), shortRest)
    }
}
