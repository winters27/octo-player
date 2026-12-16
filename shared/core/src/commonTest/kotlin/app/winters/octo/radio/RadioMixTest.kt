package app.winters.octo.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RadioMixTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun song(
        id: String,
        artist: String,
        genre: String = "Rock",
        year: Int? = 1995,
        album: String? = "al-$id",
        rating: Int = 0,
        lastPlayedAt: Long? = null,
        title: String = id,
        ms: Long = 200_000,
    ) = RadioSong(id, title, listOf(artist), album, listOf(genre), year, ms, rating = rating, lastPlayedAt = lastPlayedAt)

    private fun mix(
        seeds: List<RadioSong>,
        library: List<RadioSong>,
        count: Int,
        seed: Int = 1,
        suggested: List<RadioSong> = emptyList(),
        before: List<RadioSong> = emptyList(),
        tuning: RadioTuning = RadioTuning(),
    ) = radioMix(RadioInput(seeds, library, suggested, before, now = now, tuning = tuning), count, Random(seed)).map { it.id }

    @Test
    fun aSongMustShareAGenreWithTheSeeds() {
        val seed = song("seed", "A")
        val library = listOf(seed, song("rock", "B"), song("jazz", "A", genre = "Jazz"))
        assertEquals(listOf("rock"), mix(listOf(seed), library, 5))
    }

    @Test
    fun theRightEraBeatsAFavoriteFromAnotherEra() {
        // Songs from the seed's era that are not favorites, against
        // favorites from twenty years on: the era wins every time, with
        // favorites asked for more often too. Ten of them, so a draw can
        // never walk past the last one into the other era (half the total
        // weight is always inside the ten).
        val seed = song("seed", "A", year = 1995)
        val near = (1..10).map { song("near$it", "N$it", year = 1994 + it % 3) }
        val far = (1..6).map { song("far$it", "F$it", year = 2014 + it).copy(liked = true) }
        listOf(RadioTuning(), RadioTuning(favorites = true)).forEach { tuning ->
            repeat(50) { run ->
                val picks = mix(listOf(seed), listOf(seed) + near + far, 3, seed = run, tuning = tuning)
                assertTrue("$tuning $picks", picks.all { it.startsWith("near") })
            }
        }
    }

    @Test
    fun songsHeardLatelyComeOnlyWhenNothingElseIs() {
        // The song heard two days ago is by far the better match (same artist,
        // same era, a favourite), so only the wait can put the other first.
        val seed = song("seed", "A")
        val heard = song("heard", "A", lastPlayedAt = now - 2 * day).copy(liked = true)
        val fresh = song("fresh", "B", year = 2015, lastPlayedAt = now - 20 * day)
        val library = listOf(seed, fresh, heard)
        repeat(20) { run ->
            assertEquals(listOf("fresh"), mix(listOf(seed), library, 1, seed = run))
            assertEquals(listOf("fresh", "heard"), mix(listOf(seed), library, 2, seed = run))
        }
    }

    @Test
    fun aOneStarSongNeverPlays() {
        val seed = song("seed", "A")
        val library = listOf(seed, song("bad", "B", rating = 1), song("ok", "C"))
        repeat(50) { assertFalse("bad" in mix(listOf(seed), library, 5, seed = it)) }
    }

    @Test
    fun fillerNeverPlays() {
        val seed = song("seed", "A")
        val library = listOf(seed, song("skit", "B", title = "Skit", ms = 40_000), song("ok", "C"))
        assertEquals(listOf("ok"), mix(listOf(seed), library, 5))
    }

    @Test
    fun anArtistWaitsItsTurn() {
        // Five artists, one of them with five songs: the first five picks are
        // by five different artists, whatever the draw.
        val seed = song("seed", "A")
        val library = listOf(seed) + (1..5).map { song("a$it", "A") } + listOf("B", "C", "D", "E").map { song("x$it", it) }
        repeat(50) { run ->
            val picks = radioMix(RadioInput(listOf(seed), library, now = now), 5, Random(run))
            assertEquals(5, picks.map { it.artists }.distinct().size)
        }
    }

    @Test
    fun twoArtistsTakeTurns() {
        val seed = song("seed", "A")
        val library = listOf(seed, song("a1", "A"), song("a2", "A"), song("b1", "B"))
        repeat(20) { run ->
            val picks = radioMix(RadioInput(listOf(seed), library, now = now), 3, Random(run))
            assertEquals(listOf("A", "B", "A"), picks.map { it.artists.single() })
        }
    }

    @Test
    fun aSmallLibraryStillFillsTheCount() {
        val seed = song("seed", "A")
        val library = listOf(seed, song("a1", "A", album = "one"), song("a2", "A", album = "one"), song("a3", "A", album = "one"))
        assertEquals(3, mix(listOf(seed), library, 3).size)
    }

    @Test
    fun theServersSuggestionsCountWithoutAGenre() {
        val seed = song("seed", "A", genre = "")
        val suggested = listOf(song("s1", "B", genre = ""), song("s2", "C", genre = ""))
        assertEquals(setOf("s1", "s2"), mix(listOf(seed), listOf(seed), 5, suggested = suggested).toSet())
    }

    // A library of close matches and as many suggestions the library does
    // not have, which carry no genre or year, so nothing but the placement
    // decides which kind plays where. "O" is a song from outside, "L" one
    // from the library.
    private val seedSong = song("seed", "A")
    private val plenty = listOf(seedSong) + (1..60).map { song("lib$it", "L$it") }
    private val found = (1..60).map { song("new$it", "S$it", genre = "", year = null) }
    private val vouching = found + plenty.drop(1)

    private fun kinds(
        tuning: RadioTuning = RadioTuning(),
        runs: Int = 200,
        count: Int = 30,
        outside: List<RadioSong> = found,
    ): List<String> =
        (0 until runs).map { run ->
            mix(listOf(seedSong), plenty, count, seed = run, suggested = outside + plenty.drop(1), tuning = tuning)
                .joinToString("") { if (it.startsWith("new")) "O" else "L" }
        }

    private fun outsideShare(radios: List<String>): Double =
        radios.sumOf { it.count { kind -> kind == 'O' } } / radios.sumOf { it.length }.toDouble()

    @Test
    fun outsideSongsWithBlankAlbumsKeepTheirShare() {
        val blank = found.map { it.copy(album = "") }
        listOf(25, 50, 75, 85).forEach { pct ->
            val radios = kinds(RadioTuning(discoveryPercent = pct), runs = 100, outside = blank)
            val share = outsideShare(radios)
            assertTrue("$pct% $share", share in pct / 100.0 - 0.04..pct / 100.0 + 0.04)
            if (pct >= 50) assertTrue("$pct% ${radios.filter { "LLL" in it }}", radios.none { "LLL" in it })
        }
    }

    @Test
    fun theSliderMovesTheOutsideShareInStepsAllTheWay() {
        val blank = found.map { it.copy(album = "") }
        val shares = listOf(0, 25, 50, 75, 100).map { pct -> outsideShare(kinds(RadioTuning(discoveryPercent = pct), runs = 60, outside = blank)) }
        assertEquals(0.0, shares.first(), 0.0)
        assertEquals(1.0, shares.last(), 0.0)
        assertTrue(shares.toString(), shares.zipWithNext().all { (a, b) -> b > a + 0.15 })
    }

    @Test
    fun aBlankAlbumIsNoAlbum() {
        assertEquals(null, song("s", "A", album = "").albumKey)
        assertEquals(null, song("s", "A", album = "  ").albumKey)
        assertEquals("al", song("s", "A", album = "al").albumKey)
    }

    @Test
    fun aLibrarySongNoSourceVouchedForWaitsWhileOutsideSongsLast() {
        val tagged = (1..40).map { song("tag$it", "T$it") }
        val vouched = (1..10).map { song("v$it", "V$it", genre = "") }
        val library = listOf(seedSong) + tagged + vouched
        repeat(50) { run ->
            val picks = mix(listOf(seedSong), library, 30, seed = run, suggested = found + vouched)
            assertEquals(30, picks.size)
            assertTrue(picks.toString(), picks.none { it.startsWith("tag") })
            assertTrue(picks.toString(), picks.count { it.startsWith("v") } >= 8)
        }
    }

    @Test
    fun aVouchedLibrarySongPlaysWithoutSharingAGenre() {
        val library = listOf(seedSong, song("other", "B", genre = "Jazz"), song("tag", "C"))
        assertEquals(listOf("other"), mix(listOf(seedSong), library, 1, suggested = listOf(song("other", "B", genre = "Jazz"))))
    }

    @Test
    fun aRadioKeptToTheLibraryFillsFromSongsThatShareAGenre() {
        val tagged = (1..40).map { song("tag$it", "T$it") }
        val vouched = (1..5).map { song("v$it", "V$it") }
        val library = listOf(seedSong) + tagged + vouched
        val onlyLibrary = RadioTuning(discoveryPercent = 0)
        repeat(50) { run ->
            val kept = mix(listOf(seedSong), library, 20, seed = run, suggested = found + vouched, tuning = onlyLibrary)
            assertEquals(20, kept.size)
            assertTrue(kept.toString(), kept.none { it.startsWith("new") })
            assertEquals(kept.toString(), 5, kept.count { it.startsWith("v") })
            val ownedOnly = mix(listOf(seedSong), library, 20, seed = run, suggested = vouched)
            assertEquals(20, ownedOnly.size)
            assertEquals(ownedOnly.toString(), 5, ownedOnly.count { it.startsWith("v") })
        }
        val early = (0 until 200).sumOf { run ->
            mix(listOf(seedSong), library, 20, seed = run, suggested = found + vouched, tuning = onlyLibrary).take(5).count { it.startsWith("v") }
        }
        assertTrue(early.toString(), early > 600)
    }

    @Test
    fun theLastPlacesFillFromSongsThatShareAGenre() {
        val tagged = (1..40).map { song("tag$it", "T$it") }
        val vouched = (1..3).map { song("v$it", "V$it") }
        val library = listOf(seedSong) + tagged + vouched
        val picks = mix(listOf(seedSong), library, 30, suggested = found.take(5) + vouched)
        assertEquals(30, picks.size)
        assertTrue(picks.take(8).toString(), picks.take(8).none { it.startsWith("tag") })
    }

    @Test
    fun songsHeardLatelyWaitBehindFreshFill() {
        val heard = (1..10).map { song("v$it", "V$it", lastPlayedAt = now - day) }
        val tagged = (1..40).map { song("tag$it", "T$it") }
        val library = listOf(seedSong) + heard + tagged
        repeat(50) { run ->
            val picks = mix(listOf(seedSong), library, 40, seed = run, suggested = found.take(10) + heard,
                tuning = RadioTuning(discoveryPercent = 25))
            assertEquals(40, picks.size)
            assertTrue(picks.toString(), picks.none { it.startsWith("v") })
        }
    }

    @Test
    fun withoutSuggestionsTheSongsThatShareAGenreMakeTheRadio() {
        val library = listOf(seedSong) + (1..20).map { song("tag$it", "T$it") }
        assertEquals(10, mix(listOf(seedSong), library, 10).size)
    }

    @Test
    fun outsideSongsLandAtRandomNotEveryThirdSong() {
        val openings = kinds().map { it.take(9) }
        assertTrue(openings.toSet().size.toString(), openings.toSet().size >= 20)
        assertTrue(openings.count { it == "LLOLLOLLO" } < 10)
    }

    @Test
    fun theShareHoldsAcrossRadios() {
        val radios = kinds()
        radios.forEach { assertEquals(30, it.length) }
        assertTrue(radios.toString(), radios.all { it.count { kind -> kind == 'O' } in 13..17 })
        val share = radios.sumOf { it.count { kind -> kind == 'O' } } / (30.0 * radios.size)
        assertTrue(share.toString(), share in 0.47..0.53)
    }

    @Test
    fun neverThreeOutsideOrLibrarySongsInARowAtDefaultFiftyPercent() {
        val radios = kinds()
        assertTrue(radios.none { "OOO" in it })
        assertTrue(radios.none { "LLL" in it })
    }

    @Test
    fun highDiscoveryNeverPlaysThreeLibrarySongsInARow() {
        val radios = kinds(RadioTuning(discoveryPercent = 85))
        assertTrue(radios.none { "LLL" in it })
        val share = radios.sumOf { it.count { kind -> kind == 'O' } } / (30.0 * radios.size)
        assertTrue(share.toString(), share in 0.82..0.88)
    }

    @Test
    fun eachDiscoveryPercentKeepsItsShare() {
        listOf(15, 25, 50, 60, 75, 85).forEach { pct ->
            val radios = kinds(RadioTuning(discoveryPercent = pct), runs = 100)
            val share = radios.sumOf { it.count { kind -> kind == 'O' } } / (30.0 * radios.size)
            val target = pct / 100.0
            assertTrue("$pct% $share", share in target - 0.04..target + 0.04)
        }
    }

    @Test
    fun onlyMyLibraryNeverPlaysAnOutsideSong() {
        val library = listOf(seedSong, song("a", "B"), song("b", "C"), song("c", "D"))
        val picks = mix(listOf(seedSong), library, 10, suggested = found, tuning = RadioTuning(discoveryPercent = 0))
        assertEquals(setOf("a", "b", "c"), picks.toSet())
        assertEquals(3, picks.size)
    }

    @Test
    fun allNewNeverPlaysAnOwnedSongEvenWhenShortOrEmpty() {
        val threeNew = found.take(3)
        val picks = mix(listOf(seedSong), plenty, 10, suggested = threeNew, tuning = RadioTuning(discoveryPercent = 100))
        assertEquals(3, picks.size)
        assertTrue(picks.toString(), picks.all { it.startsWith("new") })

        val empty = mix(listOf(seedSong), plenty, 10, suggested = emptyList(), tuning = RadioTuning(discoveryPercent = 100))
        assertTrue(empty.isEmpty())

        val recentLibrary = listOf(seedSong) + (1..10).map { song("rec$it", "R$it", lastPlayedAt = now - day) }
        val pureNew = mix(listOf(seedSong), recentLibrary, 10, suggested = threeNew, tuning = RadioTuning(discoveryPercent = 100))
        assertEquals(3, pureNew.size)
        assertTrue(pureNew.all { it.startsWith("new") })
    }

    @Test
    fun aShareTheOutsideSongsCannotReachEndsWithoutABlockOfLibrarySongs() {
        val few = found.take(35) + plenty.drop(1)
        val radios = (0 until 200).map { run ->
            mix(listOf(seedSong), plenty, 50, seed = run, suggested = few, tuning = RadioTuning(discoveryPercent = 85))
                .joinToString("") { if (it.startsWith("new")) "O" else "L" }
        }
        assertTrue(radios.filter { "LLL" in it }.toString(), radios.none { "LLL" in it })
        assertTrue(radios.all { it.count { kind -> kind == 'O' } >= 33 })
    }

    @Test
    fun pacedShareFollowsWhatThereIs() {
        assertEquals(0.35, pacedShare(0.35, 60, 60, 30), 1e-9)
        assertEquals(0.7, pacedShare(0.85, 35, 400, 50), 1e-9)
        assertEquals(0.8, pacedShare(0.35, 100, 10, 50), 1e-9)
        assertEquals(0.25, pacedShare(0.85, 5, 15, 50), 1e-9)
        assertEquals(0.35, pacedShare(0.35, 0, 0, 50), 1e-9)
    }

    @Test
    fun theRunCapHoldsWhereverADrawLands() {
        listOf(RadioAdventure.Focused, RadioAdventure.Balanced, RadioAdventure.Wander).forEach { adventure ->
            val balanced = kinds(RadioTuning(adventure = adventure), runs = 300)
            assertTrue("$adventure ${balanced.filter { "OOO" in it }}", balanced.none { "OOO" in it })
            assertTrue("$adventure ${balanced.filter { "LLL" in it }}", balanced.none { "LLL" in it })
            val lots = kinds(RadioTuning(discoveryPercent = 60, adventure = adventure), runs = 300)
            assertTrue("$adventure ${lots.filter { "LLL" in it }}", lots.none { "LLL" in it })
        }
    }

    @Test
    fun theRunCarriesOnFromTheSongsBefore() {
        // Two songs from outside the library just played (the end of the
        // last Autoplay batch): the next pick is the library's.
        val before = listOf(song("x1", "X1", genre = "", year = null), song("x2", "X2", genre = "", year = null))
        repeat(200) { run ->
            val first = mix(listOf(seedSong), plenty, 1, seed = run, suggested = vouching, before = before).single()
            assertTrue(first, first.startsWith("lib"))
        }
        // The phone names the kinds itself, since its `before` holds only
        // library songs.
        repeat(200) { run ->
            val first = radioMix(
                RadioInput(listOf(seedSong), plenty, vouching, now = now, beforeOutside = listOf(false, true, true)), 1, Random(run),
            ).single().id
            assertTrue(first, first.startsWith("lib"))
        }
        assertEquals(2, runOf(listOf(false, true, true)))
        assertEquals(-1, runOf(listOf(true, false)))
        assertEquals(0, runOf(emptyList()))
    }

    @Test
    fun tightVarietyStillSpacesOtherVersionsOfASong() {
        // Twelve songs in four versions each, every version by its own artist
        // on its own album: Tight brings artists back sooner, never the same
        // song in another version.
        val seed = song("seed", "Z")
        val library = listOf(seed) + (1..12).flatMap { t -> (1..4).map { v -> song("t$t-$v", "Artist $t-$v", title = "Title $t") } }
        repeat(100) { run ->
            val titles = radioMix(
                RadioInput(listOf(seed), library, now = now, tuning = RadioTuning(variety = RadioVariety.Tight)), 20, Random(run),
            ).map { it.title }
            val close = titles.indices.any { i -> (1..8).any { d -> i + d < titles.size && titles[i] == titles[i + d] } }
            assertFalse(titles.toString(), close)
        }
    }

    @Test
    fun focusedStillDrawsFromMoreThanAHandful() {
        // Three hundred songs alike: Focused keeps to the best of them, but
        // from the usual two hundred, not a smaller pool.
        val seed = song("seed", "Z")
        val library = listOf(seed) + (1..300).map { song("s$it", "S$it") }
        val picked = (0 until 100).flatMapTo(HashSet()) { run ->
            radioMix(RadioInput(listOf(seed), library, now = now, tuning = RadioTuning(adventure = RadioAdventure.Focused)), 10, Random(run)).map { it.id }
        }
        assertTrue(picked.size.toString(), picked.size > 30)
    }

    @Test
    fun outsideDueFollowsItsRules() {
        val random = Random(1)
        assertFalse(outsideDue(0.0, 5, 0, 0, random))
        assertTrue(outsideDue(1.0, 5, 5, 3, random))
        // Too far behind the share: outside, whatever the draw.
        assertTrue(outsideDue(0.35, 4, 0, -4, random))
        // Too far ahead of it: the library.
        assertFalse(outsideDue(0.35, 2, 2, 2, random))
        // Two outside in a row is the most under half; two library in a row over half.
        assertFalse(outsideDue(0.35, 5, 2, 2, random))
        assertTrue(outsideDue(0.85, 5, 5, -2, random))
    }

    @Test
    fun focusedStaysCloserThanWander() {
        // Forty songs a year apart from the seed's year on: the closer, the
        // better the match.
        val seed = song("seed", "A", year = 1995)
        val library = listOf(seed) + (0 until 40).map { song("y$it", "Y$it", year = 1995 + it) }
        fun distance(adventure: RadioAdventure): Double = (0 until 200).sumOf { run ->
            radioMix(RadioInput(listOf(seed), library, now = now, tuning = RadioTuning(adventure = adventure)), 5, Random(run))
                .sumOf { (it.year!! - 1995).toDouble() }
        } / 1000.0
        val focused = distance(RadioAdventure.Focused)
        val balanced = distance(RadioAdventure.Balanced)
        val wander = distance(RadioAdventure.Wander)
        assertTrue("$focused $balanced $wander", focused < balanced && balanced < wander)
    }

    @Test
    fun tightVarietyLetsAnArtistBackSooner() {
        // Six artists with eight songs each. Normal spacing keeps an artist
        // at least four picks apart; Tight lets one back after two others.
        val seed = song("seed", "Z")
        val library = listOf(seed) + (1..6).flatMap { a -> (1..8).map { song("a$a-$it", "Artist $a") } }
        fun closeRepeats(variety: RadioVariety): Int = (0 until 100).count { run ->
            val artists = radioMix(RadioInput(listOf(seed), library, now = now, tuning = RadioTuning(variety = variety)), 12, Random(run))
                .map { it.artists.single() }
            artists.indices.any { i -> (1..3).any { d -> i + d < artists.size && artists[i] == artists[i + d] } }
        }
        assertTrue(closeRepeats(RadioVariety.Tight) > 0)
        assertEquals(0, closeRepeats(RadioVariety.Normal))
    }

    @Test
    fun favoritesMoreOftenPlaysMoreFavorites() {
        // The favorites are four years off the seed, so on merit they come
        // just after the rest; asked for, they come first.
        val seed = song("seed", "A", year = 1995)
        val rest = (1..15).map { song("r$it", "R$it", year = 1995) }
        val liked = (1..15).map { song("f$it", "F$it", year = 1999).copy(liked = true) }
        val library = listOf(seed) + rest + liked
        fun favorites(on: Boolean): Double = (0 until 200).sumOf { run ->
            radioMix(RadioInput(listOf(seed), library, now = now, tuning = RadioTuning(favorites = on)), 10, Random(run))
                .count { it.liked }.toDouble()
        } / 200.0
        val off = favorites(false)
        val on = favorites(true)
        assertTrue("$off $on", on >= off + 1.0)
    }

    @Test
    fun theFirstSeedAndExcludedSongsAreNeverPicked() {
        val seed = song("seed", "A")
        val library = listOf(seed, song("x", "B"), song("y", "C"))
        val picks = radioMix(RadioInput(listOf(seed), library, exclude = setOf("x"), now = now), 5, Random(3)).map { it.id }
        assertEquals(listOf("y"), picks)
    }

    @Test
    fun theSameDrawGivesTheSameMix() {
        val seed = song("seed", "A")
        val library = listOf(seed) + (1..30).map { song("s$it", "Artist ${it % 7}", year = 1990 + it % 10) }
        assertEquals(mix(listOf(seed), library, 10, seed = 9), mix(listOf(seed), library, 10, seed = 9))
    }

    @Test
    fun spacingGrowsWithTheLibrary() {
        assertEquals(8, radioSpacing(0))
        assertEquals(16, radioSpacing(60_000))
        assertEquals(30, radioSpacing(1_000_000))
    }
}
