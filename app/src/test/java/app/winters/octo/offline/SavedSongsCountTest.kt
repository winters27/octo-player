package app.winters.octo.offline

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// The memory log's count of saved songs counts songs, not the names they
// are saved under: two names of one song count once, a name with nothing
// saved counts nothing, and a name that is no song's counts nothing.
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SavedSongsCountTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var store: StreamCache? = null

    @After
    fun release() {
        store?.let { it.cache.release() }
    }

    // Saves four bytes under `key`, as the player's writer does: it holds the
    // span it writes, then lets it go.
    private fun save(cache: Cache, key: String) {
        val hole = cache.startReadWrite(key, 0, 4)
        try {
            val sink = CacheDataSink(cache, CacheDataSink.DEFAULT_FRAGMENT_SIZE)
            sink.open(DataSpec.Builder().setUri(Uri.parse("octo-stream://song/x")).setKey(key).setLength(4).build())
            sink.write(byteArrayOf(1, 2, 3, 4), 0, 4)
            sink.close()
        } finally {
            if (!hole.isCached) cache.releaseHoleSpan(hole)
        }
    }

    @Test
    fun savedSongsCountsSongsNotNames() {
        val kept = StreamCache(context, OfflineSettings(context)).also { store = it }
        // Songs are kept as they play, as the app starts out.
        runBlocking { withTimeout(5_000) { kept.enabled.first { it } } }
        save(kept.cache, "server:a|ext-1|audio/webm|raw")
        save(kept.cache, "server:a|ext-1|audio/mp4|raw")
        // A name the store knows with nothing saved under it.
        kept.cache.applyContentMetadataMutations("server:a|ext-2|audio/webm|raw", ContentMetadataMutations().set("octo_test", 1L))
        // A name that is no song's.
        save(kept.cache, "|audio/webm|raw")
        assertTrue("server:a|ext-2|audio/webm|raw" in kept.cache.keys)
        assertTrue(kept.cache.getCachedSpans("server:a|ext-2|audio/webm|raw").isEmpty())
        assertTrue(kept.cache.getCachedSpans("|audio/webm|raw").isNotEmpty())
        assertEquals(1, kept.savedSongs())
    }
}
