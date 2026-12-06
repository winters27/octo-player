package app.winters.octo.health

import app.winters.octo.subsonic.AlbumRule
import app.winters.octo.subsonic.MergeReason
import java.util.Locale

// The words both apps use for library health, so a finding reads the same
// on the phone and the desktop: what each check is called, what it means,
// and what to do about it.

// A count with its noun, "1 song" or "2,256 songs".
fun countText(count: Int, one: String, many: String): String =
    if (count == 1) "1 $one" else String.format(Locale.ROOT, "%,d %s", count, many)

fun HealthCheck.title(): String = when (this) {
    HealthCheck.Duplicates -> "Songs you have twice"
    HealthCheck.SplitAlbums -> "Albums split apart"
    HealthCheck.NoLength -> "Songs with no length"
    HealthCheck.NoTrackNumber -> "No track number"
    HealthCheck.NoAlbumArtist -> "No album artist"
    HealthCheck.NoCover -> "No cover art"
    HealthCheck.NoYear -> "No year"
    HealthCheck.NoGenre -> "No genre"
}

// How much a check found, in its own terms.
fun HealthCheck.countLabel(count: Int): String = when (this) {
    HealthCheck.Duplicates -> countText(count, "song with more than one copy", "songs with more than one copy")
    HealthCheck.SplitAlbums -> countText(count, "album", "albums")
    else -> countText(count, "song", "songs")
}

// What a finding means for the listener.
fun HealthCheck.meaning(): String = when (this) {
    HealthCheck.Duplicates ->
        "The same recording is in your library more than once, so it shows up twice in your lists and takes up space."
    HealthCheck.SplitAlbums ->
        "Each of these albums shows up as more than one album, because its songs' tags do not agree."
    HealthCheck.NoLength ->
        "The server could not tell how long these songs are, which usually means the file is damaged or cut short."
    HealthCheck.NoTrackNumber ->
        "These songs are on albums but have no track number, so their albums play out of order."
    HealthCheck.NoAlbumArtist ->
        "Without an album artist, an album can be filed under each song's own artist and fall apart."
    HealthCheck.NoCover ->
        "These songs have no picture, so they show a blank square."
    HealthCheck.NoYear ->
        "These songs have no year, so year filters leave them out and they sort last by year."
    HealthCheck.NoGenre ->
        "These songs have no genre, so genre pages and genre filters leave them out."
}

// `meaning` for `count` findings: one album or song is "this", not "these".
// Copies and album artists keep their one sentence.
fun HealthCheck.meaning(count: Int, crossLibrary: Boolean = false): String = if (this == HealthCheck.SplitAlbums && crossLibrary) {
    if (count == 1) "This album shows up as more than one album, because its songs are in different libraries on your server."
    else "Each of these albums shows up as more than one album, because its songs are in different libraries on your server."
} else if (count != 1) meaning() else when (this) {
    HealthCheck.SplitAlbums -> "This album shows up as more than one album, because its songs' tags do not agree."
    HealthCheck.NoLength -> "The server could not tell how long this song is, which usually means the file is damaged or cut short."
    HealthCheck.NoTrackNumber -> "This song is on an album but has no track number, so its album plays out of order."
    HealthCheck.NoCover -> "This song has no picture, so it shows a blank square."
    HealthCheck.NoYear -> "This song has no year, so year filters leave it out and it sorts last by year."
    HealthCheck.NoGenre -> "This song has no genre, so genre pages and genre filters leave it out."
    HealthCheck.Duplicates, HealthCheck.NoAlbumArtist -> meaning()
}

// What to do about it.
fun HealthCheck.advice(): String = when (this) {
    HealthCheck.Duplicates ->
        "The first copy of each is the one to keep: it sounds best, or has the fullest tags. " +
            "Remove the others, unless a copy belongs to an album you want to keep whole."
    HealthCheck.SplitAlbums ->
        "Give every song of the album the same album title, album artist and year with a tag editor, then let the server rescan."
    HealthCheck.NoLength ->
        "Play one to check. If it will not play, replace the file."
    HealthCheck.NoCover ->
        "Add a picture to the files, or put a cover image in the album's folder, then let the server rescan."
    HealthCheck.NoTrackNumber, HealthCheck.NoAlbumArtist, HealthCheck.NoYear, HealthCheck.NoGenre ->
        "Add the missing tag with a tag editor, then let the server rescan."
}

// Why a set's copies were taken for one recording.
fun DuplicateBasis.words(): String = when (this) {
    DuplicateBasis.Tags -> "Tagged as the same recording"
    DuplicateBasis.TitleAndLength -> "Same title, artist and length"
}

// Which copy to keep and why, for a set whose best copy sounds like `best`.
fun BestReason.words(best: String): String = when (this) {
    BestReason.Sound -> "Keep the first, $best"
    BestReason.Tags -> "They sound alike; the first has fuller tags"
    BestReason.None -> "They sound alike"
}

// One line for a set of copies: "3 copies. Same title, artist and length.
// Keep the first, FLAC, 24-bit, 96 kHz."
fun <T> DuplicateGroup<T>.summary(fields: HealthFields<T>): String =
    "${copies.size} copies. ${basis.words()}. ${bestReason.words(qualityText(best, fields))}."

// A heading for a set of copies: the song and its artist.
fun <T> DuplicateGroup<T>.heading(fields: HealthFields<T>): String {
    val artist = fields.artist(best)?.takeIf(String::isNotBlank)
    return if (artist == null) fields.title(best) else "${fields.title(best)} by $artist"
}

// A heading for a split album and what its parts disagree on.
fun <T> SplitAlbum<T>.heading(): String {
    val by = if (artist.isBlank()) title.trim() else "${title.trim()} by ${artist.trim()}"
    return "$by, shown as ${parts.size} albums"
}

// Why the parts are one album, when their album artists differ, then
// what they disagree on.
// With the server's rule (`rule`), an album whose only differences are
// "something else in the tags" reads that its parts are in different
// folders, when the server groups albums by folder (or only by folder).
fun <T> SplitAlbum<T>.summary(rule: AlbumRule? = null): String {
    val folders = rule == AlbumRule.Folder || rule == AlbumRule.FolderOnly
    val byFolder = folders && differences.isNotEmpty() && differences.all { it.kind == AlbumDifference.Other }
    val why = if (byFolder) listOf(SPLIT_BY_FOLDER) else differences.map { it.words() }
    return (reasons.map { it.words() } + why).joinToString(" ")
}

// The words for a split album kept apart by libraries: the reasons and the
// differences that can be named, and nothing for "something else", which only
// guesses there is a difference. An album whose tags agree has no words.
fun <T> SplitAlbum<T>.crossLibrarySummary(): String =
    (reasons.map { it.words() } + differences.filter { it.kind != AlbumDifference.Other }.map { it.words() }).joinToString(" ")

// Why parts by different album artists were taken for one album.
fun SplitReason.words(): String = when (basis) {
    SplitBasis.SharedArtist ->
        if (song.isNotBlank()) {
            "One album filed under two artists: the part by ${other.trim()} has ${song.trim()} by ${artist.trim()}."
        } else {
            "One album filed under two artists: the part by ${other.trim()} names ${artist.trim()} too."
        }
    SplitBasis.SameRelease -> "The parts are tagged as the same MusicBrainz release."
    SplitBasis.SameReleaseGroup -> "The parts are tagged as the same MusicBrainz release group."
    SplitBasis.SameBarcode -> "The parts carry the same barcode, $value."
    SplitBasis.SameLabelAndYear -> "The parts came out on the same label in the same year: $value."
}

fun AlbumDifferenceValues.words(): String {
    val listed = values.joinToString(", ") { it.trim().ifBlank { "none" } }
    // A space before or after the words is there but cannot be seen.
    val spaceOnly = values.map { it.trim() }.distinct().size == 1
    return when {
        spaceOnly && kind == AlbumDifference.Title -> "The album title has a stray space on some songs."
        spaceOnly && kind == AlbumDifference.AlbumArtist -> "The album artist has a stray space on some songs."
        else -> byKind(listed)
    }
}

private fun AlbumDifferenceValues.byKind(listed: String): String {
    return when (kind) {
        AlbumDifference.Title -> "The album title is written differently: $listed."
        AlbumDifference.AlbumArtist -> "The album artist differs: $listed."
        AlbumDifference.Year -> "The year differs: $listed."
        AlbumDifference.Other -> "Something else in the tags differs, often a release date or an album id on only some songs."
    }
}

// How a copy sounds, in a few words: "FLAC, 24-bit, 96 kHz" or "MP3,
// 320 kbps". Only what the server says.
fun <T> qualityText(song: T, fields: HealthFields<T>): String =
    qualityText(fields.format(song), fields.lossless(song), fields.bitDepth(song), fields.sampleRate(song), fields.bitRate(song))

fun qualityText(format: String?, lossless: Boolean, bitDepth: Int?, sampleRate: Int?, bitRate: Int?): String {
    val parts = ArrayList<String>()
    format?.takeIf(String::isNotBlank)?.let { parts += it.uppercase(Locale.ROOT) }
    if (lossless) {
        bitDepth?.takeIf { it > 0 }?.let { parts += "$it-bit" }
        sampleRate?.takeIf { it > 0 }?.let { parts += rateText(it) }
    } else {
        bitRate?.takeIf { it > 0 }?.let { parts += "$it kbps" }
    }
    return parts.joinToString(", ").ifEmpty { "unknown quality" }
}

// 44100 as "44.1 kHz", 96000 as "96 kHz".
private fun rateText(hz: Int): String {
    val tenths = (hz + 50) / 100
    return if (tenths % 10 == 0) "${tenths / 10} kHz" else "${tenths / 10}.${tenths % 10} kHz"
}

// The line under the page's title.
fun <T> HealthReport<T>.overview(): String = healthOverview(checked, findings.size)

// The same from how many songs were checked and how many checks found
// something.
fun healthOverview(checked: Int, kinds: Int): String {
    val checkedText = "Checked ${countText(checked, "song", "songs")}."
    // The page says the rest when there is nothing to fix.
    if (kinds == 0) return checkedText
    return "$checkedText ${if (kinds == 1) "One thing" else "$kinds things"} could be better."
}

// What the page says when there is nothing to fix.
const val HEALTH_ALL_CLEAR = "No second copies, no split albums and no missing tags. There is nothing to fix."

// Who can fix a check, and what to do by hand. The sentences are the words
// table's (docs/library-health-words.json, which every surface renders).

const val MIXED_PREFIX = "Songs on your Octo server: "

const val PERSONAL_ONLY_FIX_NOTE = "Fixes here apply only to songs in your library. Editing a shared pool copy detaches a personal copy toward your storage limit."

const val SPLIT_BY_FOLDER = "The songs' tags agree, but your library server groups albums by folder, and these parts are in different folders."

const val CROSS_LIBRARY_LINE = "Not joined: these songs are in different libraries on your server."

const val UNSURE_AFTER =
    "If an album still shows apart after the server's next scan, put its songs in one folder, or give them one MusicBrainz release id with a tag editor."

// What a check's fix is called inside a sentence: "fix these copies".
fun HealthCheck.fixVerb(): String = when (this) {
    HealthCheck.Duplicates -> "fix these copies"
    HealthCheck.SplitAlbums -> "join these albums"
    HealthCheck.NoTrackNumber -> "look these songs up"
    HealthCheck.NoAlbumArtist, HealthCheck.NoYear, HealthCheck.NoGenre -> "fill these tags in"
    HealthCheck.NoCover -> "find these covers"
    HealthCheck.NoLength -> "find better copies of these songs"
}

// `fixVerb` for `count` findings: one album, song or cover is "this", not
// "these". Copies stay plural, as a set is always two or more.
fun HealthCheck.fixVerb(count: Int): String = if (count != 1) fixVerb() else when (this) {
    HealthCheck.Duplicates -> fixVerb()
    HealthCheck.SplitAlbums -> "join this album"
    HealthCheck.NoTrackNumber -> "look this song up"
    HealthCheck.NoAlbumArtist, HealthCheck.NoYear, HealthCheck.NoGenre -> "fill this tag in"
    HealthCheck.NoCover -> "find this cover"
    HealthCheck.NoLength -> "find a better copy of this song"
}

// The sentence for why a check cannot be fixed here, with `{verb}` filled
// for `count` findings (more than one unless told).
fun Refusal.words(check: HealthCheck, count: Int = 2): String = when (this) {
    Refusal.OwnerOnly -> "Only your server's owner can ${check.fixVerb(count)}, from Library health in the Octo app or on Octo's dashboard."
    Refusal.Unknown -> "Your server's owner can ${check.fixVerb(count)} from Library health on Octo's dashboard."
    Refusal.NoUsername -> "Sign in with your username to fix these here."
    Refusal.OffListener ->
        "Library actions are off on this server, so nothing can be fixed from here. " +
            "Your server's owner can turn them on under Library actions on Octo's dashboard."
    is Refusal.AdminBlockers -> blockerWords(check, count)
    Refusal.CannotCovers -> "This server cannot look covers up."
    Refusal.CannotTags -> "This server cannot change these tags."
    Refusal.CannotRemove -> "This server cannot remove songs."
    is Refusal.NoSource -> "Finding a higher quality copy needs ${sourcesText(sources)} set up on this server."
    is Refusal.NoSourceListener -> "Your server's owner has not set up ${sourcesText(sources)} here."
    Refusal.NotListedListener -> "Your server's owner can add you to the library actions allowed list to ${check.fixVerb(count)} here."
    Refusal.RehearsalListener -> "Library actions are in rehearsal mode on this server, so your server's owner has paused fixes for now."
    Refusal.ActionOffListener -> when (check) {
        HealthCheck.Duplicates -> "Your server's owner has not turned on Delete here."
        else -> "Your server's owner has not turned on Better quality here."
    }
}

// The download sources a NoSource sentence names; none reads "a download source".
private fun sourcesText(sources: String): String = sources.trim().ifEmpty { "a download source" }

// The action besides Library actions that a check's fix needs turned on, as
// the words table names it ("delete", "betterQuality"); null when it needs none.
fun HealthCheck.blockerAction(): String? = when (this) {
    HealthCheck.Duplicates -> "delete"
    HealthCheck.NoLength -> "betterQuality"
    else -> null
}

// "To fix these copies here, open Library actions on Octo's dashboard and
// turn library actions and the Delete action on, add yourself to the allowed
// list and turn rehearsal off." Every blocker in one sentence: the check's
// own action joins "turn library actions on" when both are off; two items
// read "a and b", three "a, b and c".
private fun Refusal.AdminBlockers.blockerWords(check: HealthCheck, count: Int): String {
    val action = when (check.blockerAction()) {
        "delete" -> "the Delete action"
        "betterQuality" -> "the Better quality action"
        else -> null
    }
    val items = ArrayList<String>()
    when {
        off && actionOff && action != null -> items += "turn library actions and $action on"
        off -> items += "turn library actions on"
        actionOff && action != null -> items += "turn on $action"
    }
    if (notAllowed) items += "add yourself to the allowed list"
    if (rehearsal) items += "turn rehearsal off"
    if (items.isEmpty()) return Refusal.Unknown.words(check, count)
    val list = if (items.size == 1) items[0] else items.dropLast(1).joinToString(", ") + " and " + items.last()
    return "To ${check.fixVerb(count)} here, open Library actions on Octo's dashboard and $list."
}

// The refusal as a page says it: on a page that mixes songs of the Octo
// server with songs from elsewhere, it names which songs it is about.
// `banner`: the dashboard's banner already names what an admin turns on
// page-wide, so only the check's own action is said, and nothing (null) when
// there is none; the apps never show a banner.
fun Refusal.sentence(check: HealthCheck, mixed: Boolean = false, banner: Boolean = false, count: Int = 2): String? {
    val own = if (banner && this is Refusal.AdminBlockers) bannerWords(check, count) ?: return null else words(check, count)
    return if (mixed) MIXED_PREFIX + own.replaceFirstChar { it.lowercase() } else own
}

// What an admin-blockers sentence says under the dashboard's banner: the check's own action, which the banner lacks.
private fun Refusal.AdminBlockers.bannerWords(check: HealthCheck, count: Int): String? {
    val action = when (check.blockerAction()) {
        "delete" -> "the Delete action"
        "betterQuality" -> "the Better quality action"
        else -> null
    }
    return if (actionOff && action != null) "To ${check.fixVerb(count)} here, also turn on $action under Library actions." else null
}

// What to do by hand for a check: today's advice, and for split albums the
// advice that fits how the server groups albums (today's advice when the
// server has not said).
// `crossLibrary`: every split album is kept apart by libraries, which no
// folder or release id can help, so the advice is to move the songs into one library.
// `count`: how many findings the check has; one song is "it", not "one".
fun HealthCheck.handAdvice(rule: AlbumRule?, crossLibrary: Boolean = false, count: Int = 2): String = when {
    this == HealthCheck.SplitAlbums && crossLibrary -> "Move ${if (count == 1) "the" else "each"} album's songs into one library, then let the server rescan."
    this == HealthCheck.NoLength && count == 1 -> "Play it to check. If it will not play, replace the file."
    this != HealthCheck.SplitAlbums || rule == null -> advice()
    rule == AlbumRule.Tags ->
        "Give every song of the album the same album title, album artist, year and MusicBrainz release id with a tag editor, then let the server rescan."
    rule == AlbumRule.FolderOnly -> "Put the album's songs in one folder, then let the server rescan."
    else -> "Put the album's songs in one folder, or give them one MusicBrainz release id with a tag editor, then let the server rescan."
}

fun HealthCheck.handLine(rule: AlbumRule?, crossLibrary: Boolean = false, count: Int = 2): String = "By hand: ${handAdvice(rule, crossLibrary, count)}"

// What a check's page says: the meaning, then either what the server's fixes
// do, what to do by hand, or why it cannot be fixed here with the hand line
// apart (`hand`, set only with a refusal). `who` is the refusal's own sentence, already the
// end of `primary`, for a window that sets it apart from the meaning.
data class CheckWords(val primary: String, val hand: String?, val who: String? = null)

// Whether nobody can fix a check from any page, its owner included: split albums that are all
// kept apart by libraries, which no join can make one.
fun nobodyCanFix(check: HealthCheck, crossLibrary: Boolean): Boolean = check == HealthCheck.SplitAlbums && crossLibrary

// `count`: how many findings the check has, so one reads "this song";
// `crossLibrary`: every split album is kept apart by libraries, so nobody can join them: the
// page has no who line (`who` is null, never empty), only the meaning and the move by hand.
fun checkWords(
    check: HealthCheck,
    refusal: Refusal?,
    rule: AlbumRule?,
    fixable: Boolean,
    mixed: Boolean = false,
    banner: Boolean = false,
    count: Int = 2,
    crossLibrary: Boolean = false,
): CheckWords {
    val meaning = check.meaning(count, crossLibrary)
    if (nobodyCanFix(check, crossLibrary)) {
        return if (refusal == null && !fixable) {
            CheckWords("$meaning ${check.handAdvice(rule, crossLibrary, count)}", null)
        } else {
            CheckWords(meaning, check.handLine(rule, crossLibrary, count))
        }
    }
    return if (refusal == null) {
        CheckWords("$meaning ${if (fixable) check.fixMeaning(count) else check.handAdvice(rule, crossLibrary, count)}", null)
    } else {
        val who = refusal.sentence(check, mixed, banner, count)
        val said = who?.let { " $it" }.orEmpty()
        CheckWords("$meaning$said", check.handLine(rule, crossLibrary, count), who)
    }
}

// After a join: how many albums still show apart, and why, one line for each
// reason that applies, then the line for albums the server could not say
// about.
fun afterLine(reason: MergeReason, albums: Int): String {
    val shows = if (albums == 1) "1 album still shows" else String.format(Locale.ROOT, "%,d albums still show", albums)
    return when (reason) {
        MergeReason.Folder ->
            "$shows apart: your library server groups albums by folder. " +
                "Put each album's songs in one folder, or give them one MusicBrainz release id with a tag editor, then let the server rescan."
        MergeReason.FolderOnly ->
            "$shows apart: your library server groups albums only by folder. Put each album's songs in one folder, then let the server rescan."
        MergeReason.ReleaseIds ->
            "$shows apart: their songs do not all have the same MusicBrainz release id. " +
                "Give every song of each album the same release id with a tag editor, then let the server rescan."
        MergeReason.Libraries ->
            "$shows apart: their songs are in different libraries on your server, so they cannot become one album there."
    }
}

// The lines for `albums`, how many albums still show apart for each reason,
// then the general line when `unsure`, each as its own line; a run's
// summary joins them with a space.
fun afterLines(albums: Map<MergeReason, Int>, unsure: Boolean): List<String> {
    val lines = ArrayList<String>()
    for (reason in MergeReason.entries) albums[reason]?.takeIf { it > 0 }?.let { lines += afterLine(reason, it) }
    if (unsure) lines += UNSURE_AFTER
    return lines
}

// The head of a join's line in a run's summary.
enum class JoinHead {
    Moved,
    Gave,
    Matched,
    ;

    fun words(songs: Int = 0): String = when (this) {
        Moved -> "moved ${countText(songs, "song", "songs")} onto their album"
        Gave -> "gave ${countText(songs, "song", "songs")} their album's tags"
        Matched -> "The album tags already matched."
    }
}

// The line on the Join sheet about how the server groups albums: songs in
// other folders keep showing apart. None when the server groups by tags or
// has not said.
fun joinRuleLine(rule: AlbumRule?): String? = when (rule) {
    AlbumRule.Folder ->
        "Your library server groups albums by folder. Songs in other folders keep showing apart after this join; " +
            "to join them, put the album's songs in one folder or give them one MusicBrainz release id with a tag editor."
    AlbumRule.FolderOnly ->
        "Your library server groups albums only by folder. Songs in other folders keep showing apart after this join; " +
            "put the album's songs in one folder."
    else -> null
}

// A paragraph for display: its last two words joined by a no-break space, so its last line never
// holds one word alone. Only what is drawn changes; the words themselves, and the table's, never do.
fun String.noLoneWord(): String {
    val at = trimEnd().lastIndexOf(' ')
    return if (at <= 0 || at == length - 1) this else substring(0, at) + ' ' + substring(at + 1)
}
