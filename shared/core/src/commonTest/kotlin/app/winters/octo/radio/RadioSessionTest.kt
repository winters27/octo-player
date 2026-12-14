package app.winters.octo.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioSessionTest {
    @Test
    fun effectivePercentAndConflictAndLibraryOnlyPrecedence() {
        val session = ActiveRadioSession<String>(
            sessionId = 1L,
            kind = RadioSessionKind.SongRadio,
            seedId = "s1",
            sourceName = "One radio",
            overridePercent = 80,
            appliedPercent = 80,
        )
        assertEquals(80, effectiveDiscoveryPercent(50, session.overridePercent, libraryOnly = false))
        assertEquals(0, effectiveDiscoveryPercent(50, session.overridePercent, libraryOnly = true))

        val conflict = settingsDiscoveryConflict(50, session, libraryOnly = false)
        assertNotNull(conflict)
        assertEquals("Active radio stays at 80% for this session", conflict!!.message)

        assertNull(settingsDiscoveryConflict(50, session, libraryOnly = true))
        assertNull(settingsDiscoveryConflict(80, session, libraryOnly = false))

        assertTrue(session.needsRetune(0))
        val afterLock = session.copy(appliedPercent = 0)
        assertTrue(afterLock.needsRetune(80))
        assertFalse(afterLock.needsRetune(0))
    }

    @Test
    fun nonDestructivePartitionPreservesLeadingInterleavedAndTrailingUserSongs() {
        data class Item(val id: String, val radio: Boolean)
        val upcoming = listOf(
            Item("u-next", radio = false),
            Item("r1", radio = true),
            Item("u-mid", radio = false),
            Item("r2", radio = true),
            Item("r3", radio = true),
            Item("u-tail", radio = false),
        )
        val part = partitionUpcomingForRetune(upcoming) { it.radio }
        assertEquals(listOf("u-next"), part.leadingPinned.map { it.id })
        assertEquals(listOf("r1", "r2", "r3"), part.replaceable.map { it.id })
        assertEquals(listOf("u-mid", "u-tail"), part.trailingPinned.map { it.id })
    }

    @Test
    fun dualBucketCacheHandlesDialDownFrom100AndDialUp() {
        var cache = DualBucketCache<String>()
        assertTrue(cache.needsOutsideFetch(100))
        assertFalse(cache.needsLibraryFetch(100))

        cache = cache.recordServerFetch(100, outside = listOf("o1", "o2"), library = emptyList()) { it }
        assertFalse(cache.needsOutsideFetch(100))
        assertFalse(cache.needsOutsideFetch(60))
        assertTrue(cache.needsLibraryFetch(40))
        assertTrue(cache.needsLibraryFetch(0))

        cache = cache.recordServerFetch(0, outside = emptyList(), library = listOf("l1", "l2")) { it }
        assertFalse(cache.needsLibraryFetch(40))
        assertEquals(listOf("o1", "o2", "l1", "l2"), cache.suggestionsFor(40) { it })
        assertEquals(listOf("o1", "o2"), cache.suggestionsFor(100) { it })
        assertEquals(listOf("l1", "l2"), cache.suggestionsFor(0) { it })
    }

    @Test
    fun aChangeThatCannotFetchItsSongsKeepsTheQueue() {
        assertTrue(retuneKeepsQueue(outsideFailed = true, libraryFailed = false, picked = 0, libraryOnly = false))
        assertTrue(retuneKeepsQueue(outsideFailed = true, libraryFailed = true, picked = 40, libraryOnly = false))
        assertTrue(retuneKeepsQueue(outsideFailed = false, libraryFailed = true, picked = 0, libraryOnly = false))
        assertFalse(retuneKeepsQueue(outsideFailed = false, libraryFailed = true, picked = 40, libraryOnly = false))
        assertFalse(retuneKeepsQueue(outsideFailed = false, libraryFailed = false, picked = 0, libraryOnly = false))
        assertFalse(retuneKeepsQueue(outsideFailed = false, libraryFailed = true, picked = 0, libraryOnly = true))
    }

    @Test
    fun aFailedChangeGoesBackToTheShareTheSongsWerePickedWith() {
        assertNull(overrideAfterFailedRetune(previousOverride = null, globalDefaultPercent = 50, appliedPercent = 50))
        assertEquals(80, overrideAfterFailedRetune(previousOverride = 80, globalDefaultPercent = 50, appliedPercent = 80))
        assertEquals(50, overrideAfterFailedRetune(previousOverride = null, globalDefaultPercent = 75, appliedPercent = 50))
        assertEquals(50, overrideAfterFailedRetune(previousOverride = 75, globalDefaultPercent = 50, appliedPercent = 50))

        val changing = ActiveRadioSession<String>(
            sessionId = 1L,
            kind = RadioSessionKind.SongRadio,
            seedId = "s1",
            sourceName = "One radio",
            overridePercent = 100,
            appliedPercent = 50,
            isRetuning = true,
            shortfallNotice = ALL_NEW_SHORTFALL_NOTICE,
        )
        val kept = changing.afterFailedRetune(previousOverride = null, globalDefaultPercent = 50)
        assertFalse(kept.isRetuning)
        assertNull(kept.overridePercent)
        assertEquals("Couldn't update this radio, so it stays at 50%", kept.shownNotice)
        assertEquals(ALL_NEW_SHORTFALL_NOTICE, kept.shortfallNotice)
        assertTrue("the same share can be asked for again", kept.needsRetune(100))
    }
}
