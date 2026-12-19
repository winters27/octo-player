package app.winters.octo.look

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onLast
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import app.winters.octo.MainActivity
import app.winters.octo.OctoApp
import app.winters.octo.catalog.AlbumEntity
import app.winters.octo.catalog.ArtistEntity
import app.winters.octo.catalog.CatalogDatabase
import app.winters.octo.catalog.CatalogMerge
import app.winters.octo.catalog.TrackEntity
import app.winters.octo.data.installTestKeystore
import app.winters.octo.device.DEVICE
import app.winters.octo.home.DefaultHomeSections
import app.winters.octo.home.HomeSection
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.player.PlayerSettings
import app.winters.octo.ui.home.HomePrefs
import app.winters.octo.liveradio.LiveLineup
import app.winters.octo.liveradio.liveShown
import app.winters.octo.playback.LiveNow
import app.winters.octo.playback.NowPlaying
import app.winters.octo.playback.OctoPlaybackService
import app.winters.octo.playback.PlaybackConnection
import app.winters.octo.playback.radioId
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import app.winters.octo.catalog.ArtworkRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLooper
import java.io.File
import kotlin.random.Random

private const val MostLooks = 25

const val LOOK_PHONE = "w411dp-h914dp-420dpi"

class LookStage(private val rule: ComposeTestRule, private val softwareOverlays: Boolean = false) {
    private val app: OctoApp get() = ApplicationProvider.getApplicationContext<Application>() as OctoApp
    private var scenario: ActivityScenario<MainActivity>? = null

    fun open(before: (OctoApp) -> Unit) {
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(app).components {
                add(Fetcher.Factory<ArtworkRef.Device> { data, _, _ ->
                    Fetcher { ImageFetchResult(cover(data.key).asImage(), isSampled = false, dataSource = DataSource.MEMORY) }
                })
            }.build(),
        )
        shadowOf(app).declareComponentUnbindable(ComponentName(app, OctoPlaybackService::class.java))
        before(app)
        runBlocking {
            HomePrefs(app).dismissAccess()
            PlayerSettings(app).setReduceMotion(true)
        }
        steadyHome(true)
        seed()
        rule.mainClock.autoAdvance = false
        scenario = ActivityScenario.launch(MainActivity::class.java).also { it.onActivity { activity -> play(activity.playback) } }
        settle()
        comes(SampleAlbums[0].title)
    }

    fun turn(night: Boolean, change: (OctoApp) -> Unit) {
        RuntimeEnvironment.setQualifiers(if (night) "+night" else "+notnight")
        change(app)
        scenario!!.recreate()
        settle()
    }

    fun change(what: (OctoApp) -> Unit) {
        what(app)
        settle()
    }

    fun activity(what: (MainActivity) -> Unit) {
        scenario!!.onActivity(what)
        settle()
    }

    // Another screen size, like a 360dp phone, the app laid out again for it.
    fun resize(qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        scenario!!.recreate()
        settle()
    }

    fun showTabs() {
        val showTabs = SemanticsMatcher("shows tabs") { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(OctoStrings.t("player.show_tabs")) == true }
        if (rule.onAllNodes(showTabs).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()) {
            rule.onAllNodes(showTabs).onFirst().performSemanticsAction(SemanticsActions.OnClick)
            settle()
        }
    }

    // Whether a control named `name` can be pressed on screen now.
    fun shows(name: String): Boolean =
        rule.onAllNodes((hasContentDescription(name) or hasText(name)) and hasClickAction()).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    // Presses the control TalkBack reads as starting with `words`.
    fun press(words: String) {
        val described = SemanticsMatcher("described as $words") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith(words) } == true && SemanticsActions.OnClick in node.config
        }
        rule.onAllNodes(described).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    fun steadyHome(on: Boolean) = runBlocking {
        HomePrefs(app).setHomeSections(DefaultHomeSections.map { it.copy(shown = !on || it.section !in ShuffledSections) })
    }

    fun close() {
        scenario?.close()
    }

    fun settle(rounds: Int = 12) = repeat(rounds) {
        Thread.sleep(60)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        rule.mainClock.advanceTimeBy(250)
        ShadowLooper.idleMainLooper()
    }

    fun walk(folder: String) {
        tab("Home")
        tab("Home")
        shoot(folder, "home")
        tap("Harbor Lights")
        shoot(folder, "album")
        tab("Search")
        shoot(folder, "search")
        tab("Library")
        shoot(folder, "library")
        tab("Settings")
        tab("Settings")
        shoot(folder, "settings")
        scrollBy(1400f)
        tap("About")
        scrollBy(1400f)
        shoot(folder, "about")
        back()
        scrollBy(-1400f)
        tap("Appearance")
        shoot(folder, "appearance")
        tab("Settings")
        tab("Home")
        tab("Home")
    }

    fun shootExtras(folder: String) {
        tab("Home")
        tab("Home")
        tap("Harbor Lights")
        tab("More")
        shoot(folder, "menu")
        back()
        tab("Settings")
        tab("Settings")
        scrollBy(1400f)
        tap("About")
        scrollBy(1400f)
        tap("Octo license")
        shoot(folder, "sheet")
        back()
        back()
        scrollBy(-1400f)
        tab("Home")
        tab("Home")
        openPlayer()
        shoot(folder, "player")
        back()
        val showTabs = SemanticsMatcher("shows tabs") { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(OctoStrings.t("player.show_tabs")) == true }
        if (rule.onAllNodes(showTabs).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()) {
            rule.onAllNodes(showTabs).onFirst().performSemanticsAction(SemanticsActions.OnClick)
            settle()
        }
    }

    fun setPlayingDefault() {
        scenario!!.onActivity { activity -> play(activity.playback) }
        settle()
    }

    fun setPlayingLiveRadio() {
        val prev = radioId("https://prev.example/stream", "WRTI 90.1")
        val current = radioId("https://kexp.example/stream", "KEXP 90.3 FM")
        val next = radioId("https://next.example/stream", "FIP Radio")
        val shown = checkNotNull(liveShown(current, "Mina Solberg - Harbor Lights"))
        setNowPlaying(
            NowPlaying(
                trackId = current,
                entryId = "live-1",
                title = shown.title,
                artist = shown.subtitle,
                artwork = "device:cover0|file:///cover0",
                isPlaying = true,
                playWhenReady = true,
                live = LiveNow(shown, LiveLineup(listOf(prev, current, next), index = 1), since = 1_000L),
            ),
        )
    }

    fun setPlayingEmpty() {
        setNowPlaying(NowPlaying())
    }

    @Suppress("UNCHECKED_CAST")
    fun setNowPlaying(now: NowPlaying) {
        scenario!!.onActivity { activity ->
            val field = PlaybackConnection::class.java.getDeclaredField("_now").apply { isAccessible = true }
            (field.get(activity.playback) as MutableStateFlow<NowPlaying>).value = now
        }
        settle()
    }

    fun tab(name: String) {
        rule.onAllNodes((hasContentDescription(name) or hasText(name)) and hasClickAction()).onLast().performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    private fun comes(words: String): Boolean {
        repeat(20) {
            if (rule.onAllNodes(hasText(words)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()) return true
            settle(4)
        }
        return false
    }

    fun tap(words: String) {
        if (!comes(words)) {
            shoot("missing", words)
            error("$words never came")
        }
        rule.onAllNodes(hasText(words) and hasClickAction()).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    fun openPlayer() {
        val openLabel = OctoStrings.t("player.open")
        val controlsLabel = OctoStrings.t("player.show_controls")
        val opens = SemanticsMatcher("opens the player") { it.config.getOrNull(SemanticsActions.OnClick)?.label == openLabel }
        if (rule.onAllNodes(opens).fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()) {
            val showControls = SemanticsMatcher("shows controls") { it.config.getOrNull(SemanticsActions.OnClick)?.label == controlsLabel }
            rule.onAllNodes(showControls).onFirst().performSemanticsAction(SemanticsActions.OnClick)
            settle(12)
        }
        rule.onAllNodes(opens).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle(20)
    }

    fun back() {
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle()
    }

    fun scrollBy(dy: Float) {
        val scroller = SemanticsMatcher("scrollable") { SemanticsActions.ScrollBy in it.config }
        val nodes = rule.onAllNodes(scroller).fetchSemanticsNodes(atLeastOneRootRequired = false)
        if (nodes.isNotEmpty()) {
            rule.onAllNodes(scroller).onFirst().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, dy) }
            settle()
        }
    }

    fun shoot(folder: String, name: String, softwareOverlay: Boolean = softwareOverlays) {
        var screen = picture(softwareOverlay)
        for (look in 1..MostLooks) {
            settle(4)
            val next = picture(softwareOverlay)
            val still = next.sameAs(screen)
            screen = next
            if (still) break
            check(look < MostLooks) { "$folder/$name never holds still" }
        }
        val file = File("build/shots/$folder/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { screen.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun picture(softwareOverlay: Boolean = softwareOverlays): Bitmap {
        val windows = rule.onAllNodes(isRoot())
        val nodes = windows.fetchSemanticsNodes()
        val screen = windows[0].captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, true)
        if (nodes.size > 1) {
            val baseLoc = IntArray(2)
            (nodes[0].root as ViewRootForTest).view.getLocationOnScreen(baseLoc)
            val canvas = Canvas(screen)
            for (i in 1 until nodes.size) {
                val view = (nodes[i].root as ViewRootForTest).view
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                val dx = (loc[0] - baseLoc[0]).toFloat()
                val dy = (loc[1] - baseLoc[1]).toFloat()
                if (softwareOverlay) {
                    canvas.save()
                    try {
                        canvas.translate(dx, dy)
                        view.draw(canvas)
                    } finally {
                        canvas.restore()
                    }
                } else {
                    val overlay = windows[i].captureToImage().asAndroidBitmap()
                    canvas.drawBitmap(overlay, dx, dy, null)
                }
            }
        }
        return screen
    }

    private fun seed() = runBlocking {
        val db = CatalogMerge::class.java.declaredFields.first { it.type == CatalogDatabase::class.java }.run {
            isAccessible = true
            get(app.merge) as CatalogDatabase
        }
        val dao = db.dao()
        val tracks = SampleAlbums.flatMapIndexed { at, album ->
            album.songs.mapIndexed { index, song ->
                TrackEntity(
                    id = "t-$at-$index", sourceId = DEVICE, nativeId = "$at$index", title = song, searchKey = song.lowercase(), sortKey = song.lowercase(),
                    artist = album.artist, artistId = "ar-$at", album = album.title, albumId = "al-$at", trackNo = index + 1, discNo = 1, year = album.year,
                    durationMs = 171_000L + (index * 37 + at * 13) % 90 * 1000L, addedAt = 1_700_000_000L - at * 1000, mimeType = "audio/flac", sizeBytes = 20_000_000,
                    artwork = "device:cover$at|file:///cover$at", uri = "content://media/$at$index", albumOrder = index, genre = album.genre,
                )
            }
        }
        dao.insertTracks(tracks)
        dao.insertAlbums(
            SampleAlbums.mapIndexed { at, album ->
                AlbumEntity(
                    id = "al-$at", sourceId = DEVICE, nativeId = "$at", title = album.title, searchKey = album.title.lowercase(), sortKey = album.title.lowercase(),
                    artist = album.artist, artistId = "ar-$at", year = album.year, songCount = album.songs.size, durationMs = tracks.filter { it.albumId == "al-$at" }.sumOf { it.durationMs },
                    addedAt = 1_700_000_000L - at * 1000, artwork = "device:cover$at|file:///cover$at",
                )
            },
        )
        dao.insertArtists(
            SampleAlbums.mapIndexed { at, album ->
                ArtistEntity("ar-$at", DEVICE, album.artist, album.artist.lowercase(), album.artist.lowercase(), 1, album.songs.size, "device:cover$at|file:///cover$at")
            },
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun play(playback: PlaybackConnection) {
        val field = PlaybackConnection::class.java.getDeclaredField("_now").apply { isAccessible = true }
        (field.get(playback) as MutableStateFlow<NowPlaying>).value = NowPlaying(
            trackId = "t-0-2", entryId = "e", title = SampleAlbums[0].songs[2], artist = SampleAlbums[0].artist, artwork = "device:cover0|file:///cover0",
            album = SampleAlbums[0].title, albumId = "al-0", artistId = "ar-0", isPlaying = true, playWhenReady = true, durationMs = 200_000,
        )
    }
}

class SampleAlbum(val title: String, val artist: String, val year: Int, val genre: String, val hue: Float, val songs: List<String>)

val SampleAlbums = listOf(
    SampleAlbum("Harbor Lights", "Mina Solberg", 2024, "Indie", 18f, listOf("Low Tide", "Paper Boats", "Harbor Lights", "Salt on the Window", "Nine Bells", "Slow Ferry", "Northern Wire", "Anchor Song", "Morning Dock", "Home by Water")),
    SampleAlbum("Static Garden", "The Velvet Wires", 2023, "Alternative", 152f, listOf("Seedling", "Static Garden", "Greenhouse", "Copper Vine", "Rain Delay")),
    SampleAlbum("Night Bus Home", "Juno Okafor", 2025, "R&B", 248f, listOf("Last Stop", "Window Seat", "Streetlight Hymn", "Night Bus Home")),
    SampleAlbum("Golden Hours", "Sable & Finch", 2022, "Folk", 44f, listOf("Golden Hours", "Hayfield", "Long Shadows", "Dust")),
    SampleAlbum("Echo Season", "Paper Moons", 2021, "Electronic", 300f, listOf("Echo Season", "Afterimage", "Loop Me In")),
    SampleAlbum("Glass Summer", "Ada Reyes", 2024, "Pop", 196f, listOf("Glass Summer", "Poolside", "Sunburn", "Blue Hour")),
    SampleAlbum("River Static", "Tom Ellery", 2020, "Jazz", 88f, listOf("River Static", "Brushes", "Late Set")),
    SampleAlbum("Neon Thunder", "Kestrel", 2025, "Electronic", 336f, listOf("Neon Thunder", "Voltage", "Arc Light")),
)

private val ShuffledSections = setOf(HomeSection.Artists, HomeSection.SomethingDifferent)

private fun cover(key: String): Bitmap {
    val at = key.filter(Char::isDigit).toIntOrNull() ?: 0
    val hue = SampleAlbums[at % SampleAlbums.size].hue
    fun ink(shift: Float, s: Float, v: Float) = android.graphics.Color.HSVToColor(floatArrayOf((hue + shift + 360f) % 360f, s, v))
    val side = 600f
    val bitmap = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.shader = LinearGradient(0f, 0f, 0f, side, ink(-25f, 0.45f, 0.95f), ink(10f, 0.75f, 0.45f), Shader.TileMode.CLAMP)
    canvas.drawRect(0f, 0f, side, side, paint)
    val random = Random(at + 3)
    val sun = 90f + random.nextInt(60)
    paint.shader = RadialGradient(side * 0.5f, side * 0.42f, sun * 2.2f, intArrayOf(ink(20f, 0.25f, 1f), ink(20f, 0.25f, 1f) and 0x00FFFFFF), null, Shader.TileMode.CLAMP)
    canvas.drawCircle(side * 0.5f, side * 0.42f, sun * 2.2f, paint)
    paint.shader = null
    paint.color = ink(15f, 0.2f, 1f)
    canvas.drawCircle(side * 0.5f, side * 0.42f, sun, paint)
    repeat(4) { layer ->
        val top = side * (0.55f + layer * 0.11f)
        val lean = random.nextInt(140) - 70f
        paint.color = ink(layer * 8f, 0.7f, 0.55f - layer * 0.12f)
        canvas.drawPath(
            android.graphics.Path().apply {
                moveTo(0f, top + lean * 0.5f)
                cubicTo(side * 0.3f, top - 70f - lean, side * 0.6f, top + 80f + lean, side, top - lean * 0.4f)
                lineTo(side, side)
                lineTo(0f, side)
                close()
            },
            paint,
        )
    }
    return bitmap
}

@Implements(PlaybackConnection::class, isInAndroidSdk = false)
class SongUnderWay {
    @Implementation
    fun positionMs(): Long = 78_000
}

fun preparePhone() {
    if (!shotsAsked()) return
    installTestKeystore()
    val app = ApplicationProvider.getApplicationContext<Application>()
    if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
}

fun shotsAsked(): Boolean = System.getenv("OCTO_SHOTS") == "1"
