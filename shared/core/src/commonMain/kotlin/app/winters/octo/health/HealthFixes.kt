package app.winters.octo.health

import app.winters.octo.catalog.SongIdentity
import app.winters.octo.subsonic.LIBRARY_ACTION_COVER
import app.winters.octo.subsonic.LIBRARY_ACTION_JOIN_ALBUM
import app.winters.octo.subsonic.LIBRARY_ACTION_REMOVE
import app.winters.octo.subsonic.LIBRARY_ACTION_RESTORE
import app.winters.octo.subsonic.LIBRARY_ACTION_RETAG
import app.winters.octo.subsonic.LIBRARY_ACTION_UNDO
import app.winters.octo.subsonic.LibraryActionResult
import app.winters.octo.subsonic.LIBRARY_JOIN_MERGES
import app.winters.octo.subsonic.LibraryActionState
import app.winters.octo.subsonic.Merge
import app.winters.octo.subsonic.MergeReason
import app.winters.octo.subsonic.SongLookup
import app.winters.octo.subsonic.SongTag
import java.util.Locale

// Library health's fixes: what each finding comes to when it is put
// right, worked out from the songs alone so it can be shown before
// anything changes, and then done one song at a time through the server.
// Both apps plan and run fixes with these; only the drawing differs.

// A song's tags as the server names them, for the ones the app can see.
// Blank is null.
fun <T> tagValues(song: T, fields: HealthFields<T>): Map<String, String?> {
    fun text(value: String?) = value?.takeIf(String::isNotBlank)
    fun number(value: Int?) = value?.takeIf { it > 0 }?.toString()
    return mapOf(
        SongTag.TITLE to text(fields.title(song)),
        SongTag.ARTIST to text(fields.artist(song)),
        SongTag.ALBUM to text(fields.album(song)),
        SongTag.ALBUM_ARTIST to (if (HealthTag.AlbumArtist in fields.seen) text(fields.albumArtist(song)) else null),
        SongTag.YEAR to number(fields.year(song)),
        SongTag.GENRE to text(fields.genres(song).filter(String::isNotBlank).joinToString("; ")),
        SongTag.TRACK to number(fields.track(song)),
        SongTag.DISC to number(fields.disc(song)),
        SongTag.ISRC to text(fields.isrcs(song).firstOrNull()),
    )
}

// The report with songs fixed for one check left out of that check only,
// until the server's list catches up: a song given its year still lacks
// its genre.
fun <T> HealthReport<T>.settledFor(check: HealthCheck, ids: Set<String>, fields: HealthFields<T>): HealthReport<T> {
    if (ids.isEmpty()) return this
    val only = without(ids, fields)
    return when (check) {
        HealthCheck.Duplicates -> copy(duplicates = only.duplicates)
        HealthCheck.SplitAlbums -> copy(splitAlbums = only.splitAlbums)
        HealthCheck.NoLength -> copy(noLength = only.noLength)
        else -> {
            val tag = check.tag ?: return this
            val left = missing[tag].orEmpty().filter { fields.id(it) !in ids }
            copy(missing = if (left.isEmpty()) missing - tag else missing + (tag to left))
        }
    }
}

// One tag a fix would write: what the song says now and what it gets.
data class TagChange(val tag: String, val now: String?, val value: String, val from: String? = null)

// One tag two copies disagree on, each copy's value by the copy's id.
data class TagChoice(val tag: String, val values: Map<String, String>)

// A set of copies put right: one kept, the rest removed, and the tags the
// kept one lacks taken from the others.
data class DuplicateFix<T>(
    val keep: T,
    val remove: List<T>,
    // Why that one is kept, in plain words.
    val why: String,
    // Blank tags on the kept copy another copy can fill. Done by "fix all".
    val fills: List<TagChange>,
    // Tags the copies say differently, for a person to pick from.
    val differs: List<TagChoice>,
    // Something worth knowing first, like a copy that is the only one on
    // its album.
    val note: String?,
)

// The tags filled first, in this order.
private val FillOrder = listOf(SongTag.ALBUM, SongTag.ALBUM_ARTIST, SongTag.TRACK, SongTag.DISC, SongTag.YEAR, SongTag.GENRE, SongTag.ISRC)

// Tags that belong to an album: taken only from a copy on the same album,
// or with the album itself when the kept copy has none.
private val AlbumTags = setOf(SongTag.ALBUM, SongTag.ALBUM_ARTIST, SongTag.TRACK, SongTag.DISC, SongTag.YEAR)

// The plan for one set of copies, keeping `keep` (the best copy unless a
// person picked another).
fun <T> duplicateFix(group: DuplicateGroup<T>, fields: HealthFields<T>, keep: T = group.best): DuplicateFix<T> {
    val others = group.copies.filter { fields.id(it) != fields.id(keep) }
    val mine = tagValues(keep, fields)
    // The fullest tagged donors first.
    val donors = others.sortedByDescending { tagsOf(it, fields) }
    val myAlbum = SongIdentity.key(mine[SongTag.ALBUM])
    val fills = ArrayList<TagChange>()
    // With no album, the album comes from one donor whole: its title, album
    // artist, track and disc together.
    val albumDonor = if (myAlbum.isEmpty()) donors.firstOrNull { tagValues(it, fields)[SongTag.ALBUM] != null } else null
    for (tag in FillOrder) {
        if (mine[tag] != null) continue
        val donor = donors.firstOrNull { donor ->
            val theirs = tagValues(donor, fields)
            theirs[tag] != null && (
                tag !in AlbumTags ||
                    (albumDonor != null && fields.id(donor) == fields.id(albumDonor)) ||
                    (myAlbum.isNotEmpty() && SongIdentity.key(theirs[SongTag.ALBUM]) == myAlbum)
                )
        } ?: continue
        fills += TagChange(tag, null, tagValues(donor, fields)[tag]!!, fields.id(donor))
    }
    val differs = listOf(SongTag.TITLE, SongTag.ARTIST, SongTag.ALBUM, SongTag.ALBUM_ARTIST, SongTag.YEAR, SongTag.GENRE).mapNotNull { tag ->
        val values = LinkedHashMap<String, String>()
        mine[tag]?.let { values[fields.id(keep)] = it }
        for (other in others) tagValues(other, fields)[tag]?.let { values[fields.id(other)] = it }
        if (mine[tag] != null && values.values.distinct().size > 1) TagChoice(tag, values) else null
    }
    // A copy that is the only song of its album here takes the album with it.
    val lonely = others.firstOrNull { other ->
        val album = SongIdentity.key(fields.album(other))
        album.isNotEmpty() && album != myAlbum
    }
    val note = lonely?.let { "${copyName(it, fields)} is on ${fields.album(it)!!.trim()}, so that album will no longer have this song." }
    return DuplicateFix(keep, others, keepWhy(group, keep, fields), fills, differs, note)
}

// Why `keep` is the one kept, in words.
fun <T> keepWhy(group: DuplicateGroup<T>, keep: T, fields: HealthFields<T>): String {
    val quality = qualityText(keep, fields)
    if (fields.id(keep) != fields.id(group.best)) return "You picked this copy ($quality) to keep."
    return when (group.bestReason) {
        BestReason.Sound -> "Keeps the $quality copy, because it sounds best."
        BestReason.Tags -> "The copies sound alike, so this keeps the one with the fullest tags ($quality)."
        BestReason.None -> "The copies sound alike and have the same tags, so this keeps the first ($quality)."
    }
}

// "Holocene (MP3, 320 kbps)".
fun <T> copyName(song: T, fields: HealthFields<T>): String = "${fields.title(song)} (${qualityText(song, fields)})"

// A tag's name for people.
fun tagName(tag: String): String = when (tag) {
    SongTag.TITLE -> "Title"
    SongTag.ARTIST -> "Artist"
    SongTag.ALBUM -> "Album"
    SongTag.ALBUM_ARTIST -> "Album artist"
    SongTag.YEAR -> "Year"
    SongTag.GENRE -> "Genre"
    SongTag.TRACK -> "Track number"
    SongTag.DISC -> "Disc number"
    SongTag.ISRC -> "ISRC"
    else -> tag.replaceFirstChar { it.titlecase(Locale.ROOT) }
}

// "Year: 1998" or, over a value, "Year: 1998, was 1997".
fun TagChange.words(): String = if (now == null) "${tagName(tag)}: $value" else "${tagName(tag)}: $value, was $now"

// A split album put right: every song of the other parts takes the album
// tags of the first part, the largest unless another's album artist names
// every part's artist. Where the album artists differ, the moved songs take
// the first part's.
data class AlbumJoin<T>(val album: SplitAlbum<T>, val lead: T, val moving: List<T>) {
    val words: String
        get() {
            val count = countText(moving.size, "song", "songs")
            val kept = album.parts[0].songs.size
            val named = kept < album.parts.maxOf { it.songs.size }
            val why = if (named) ", since its album artist names every part's artist" else ""
            val head = "Moves $count onto ${album.title.trim()}, the part with ${countText(kept, "song", "songs")}$why."
            val artist = album.artist.trim()
            val differs = album.reasons.isNotEmpty() || album.differences.any { it.kind == AlbumDifference.AlbumArtist }
            return if (differs && artist.isNotEmpty()) "$head Their album artist becomes $artist." else head
        }
}

fun <T> albumJoin(album: SplitAlbum<T>): AlbumJoin<T> =
    AlbumJoin(album, album.parts[0].songs[0], album.parts.drop(1).flatMap { it.songs })

// A tag a song lacks that the rest of its album agrees on, so it can be
// filled in without looking anything up: the year or genre every other
// song of the album has, or an album artist from the album or, when every
// song is by one artist, that artist.
fun <T> fillsFromAlbum(missing: List<T>, all: List<T>, tag: HealthTag, fields: HealthFields<T>): List<Pair<T, TagChange>> {
    val name = when (tag) {
        HealthTag.Year -> SongTag.YEAR
        HealthTag.Genre -> SongTag.GENRE
        HealthTag.AlbumArtist -> SongTag.ALBUM_ARTIST
        else -> return emptyList()
    }
    val byAlbum = all.groupBy { fields.albumId(it).orEmpty() }
    return missing.mapNotNull { song ->
        val albumId = fields.albumId(song)?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
        val siblings = byAlbum[albumId].orEmpty().filter { fields.id(it) != fields.id(song) }
        val values = siblings.mapNotNull { tagValues(it, fields)[name] }.distinct()
        val value = values.singleOrNull()
            ?: if (tag == HealthTag.AlbumArtist && values.isEmpty()) {
                (siblings + song).mapNotNull { fields.artist(it)?.takeIf(String::isNotBlank) }.distinct().singleOrNull()
            } else {
                null
            }
        value?.let { song to TagChange(name, null, it) }
    }
}

// What a lookup would change: each tag found that the file says
// differently. A blank one is picked to be filled; one the file has is
// picked only when the match is sure and the tag is not the song's name.
fun SongLookup.changes(): List<Pair<TagChange, Boolean>> = SongTag.all.mapNotNull { tag ->
    val found = suggested[tag]?.takeIf(String::isNotBlank) ?: return@mapNotNull null
    val now = current[tag]?.takeIf(String::isNotBlank)
    if (now != null && now.trim() == found.trim()) return@mapNotNull null
    val named = tag == SongTag.TITLE || tag == SongTag.ARTIST || tag == SongTag.ALBUM
    TagChange(tag, now, found, source) to (now == null || (sure && !named))
}

// What the server tells about where a lookup came from: "Strong match
// from Fingerprint, on 'Mezzanine' 1998".
fun SongLookup.origin(): String {
    val how = when (confidence?.lowercase(Locale.ROOT)) {
        "strong" -> "A sure match"
        "medium" -> "A likely match"
        null -> "Found"
        else -> "A doubtful match"
    }
    val from = source?.let { " from ${sourceName(it)}" }.orEmpty()
    val on = release?.takeIf(String::isNotBlank)?.let { ", on $it" }.orEmpty()
    return "$how$from$on."
}

private fun sourceName(source: String) = when (source.lowercase(Locale.ROOT)) {
    "fingerprint" -> "the song's fingerprint"
    "database" -> "MusicBrainz"
    "catalog" -> "the catalog"
    "filetags" -> "the file's own tags"
    else -> source
}

// One thing done to one song through the server.
sealed interface FixStep {
    // The song's id on the server.
    val id: String

    // The song, for what is said about it.
    val title: String

    // `copy`: one copy of a song the library keeps another of, so the song
    // itself is still wanted and the server does not refuse it later.
    data class Remove(override val id: String, override val title: String, val copy: Boolean = false) : FixStep
    data class Retag(override val id: String, override val title: String, val tags: Map<String, String>) : FixStep
    data class JoinAlbum(override val id: String, override val title: String, val like: String) : FixStep
    data class AddCover(override val id: String, override val title: String) : FixStep
    // `replaced`: the song's file was replaced by another copy, and putting
    // it back swaps the two, leaving the newer one in the trash.
    data class Restore(override val id: String, override val title: String, val replaced: Boolean = false) : FixStep
    data class Undo(override val id: String, override val title: String) : FixStep

    val action: String
        get() = when (this) {
            is Remove -> LIBRARY_ACTION_REMOVE
            is Retag -> LIBRARY_ACTION_RETAG
            is JoinAlbum -> LIBRARY_ACTION_JOIN_ALBUM
            is AddCover -> LIBRARY_ACTION_COVER
            is Restore -> LIBRARY_ACTION_RESTORE
            is Undo -> LIBRARY_ACTION_UNDO
        }

    val with: Map<String, String>
        get() = when (this) {
            is Retag -> tags
            is JoinAlbum -> mapOf("like" to like, LIBRARY_JOIN_MERGES to "1")
            is Remove -> if (copy) mapOf("copy" to "true") else emptyMap()
            else -> emptyMap()
        }

    // The step that puts this one back, once it is done.
    val undo: FixStep?
        get() = when (this) {
            is Remove -> Restore(id, title)
            is Retag, is JoinAlbum, is AddCover -> Undo(id, title)
            // Swapping a replaced file back is undone by swapping again.
            is Restore -> if (replaced) Restore(id, title, replaced = true) else Remove(id, title)
            is Undo -> null
        }
}

// The steps that fix a set of copies: fill the kept one's blank tags,
// then remove the others.
fun <T> DuplicateFix<T>.steps(fields: HealthFields<T>, fills: List<TagChange> = this.fills): List<FixStep> = buildList {
    if (fills.isNotEmpty()) add(FixStep.Retag(fields.id(keep), fields.title(keep), fills.associate { it.tag to it.value }))
    remove.forEach { add(FixStep.Remove(fields.id(it), fields.title(it), copy = true)) }
}

fun <T> AlbumJoin<T>.steps(fields: HealthFields<T>): List<FixStep> =
    moving.map { FixStep.JoinAlbum(fields.id(it), fields.title(it), fields.id(lead)) }

// How a run of steps went.
data class FixOutcome(
    val done: List<FixStep> = emptyList(),
    // Steps that changed nothing because nothing needed changing.
    val unchanged: List<FixStep> = emptyList(),
    // Steps that could not be done, with the server's words.
    val failed: List<Pair<FixStep, String>> = emptyList(),
    // The server only rehearsed.
    val rehearsed: Boolean = false,
    // Stopped before the end.
    val stopped: Boolean = false,
    // The server's own words for steps done, when it gave any.
    val said: Map<FixStep, String> = emptyMap(),
    // What each join step's answer said about the song and its album, for
    // the done, the unchanged and the apart ones.
    val joins: Map<FixStep, JoinSaid> = emptyMap(),
    // Joins the server would not do because their album cannot become one
    // there (its songs are in different libraries): said by the run's
    // after-line, not as failures.
    val apart: List<FixStep> = emptyList(),
) {
    val removed: Set<String> get() = done.filterIsInstance<FixStep.Remove>().mapTo(HashSet()) { it.id }

    // What puts every done step back, the last first.
    val undo: List<FixStep> get() = done.asReversed().mapNotNull { it.undo }

    // The same run, counted.
    fun tally(): FixTally {
        val counted = FixTally(
            removed = done.count { it is FixStep.Remove },
            retagged = done.count { it is FixStep.Retag },
            joined = done.count { it is FixStep.JoinAlbum },
            covered = done.count { it is FixStep.AddCover },
            restored = done.count { it is FixStep.Restore },
            undone = done.count { it is FixStep.Undo },
            unchanged = unchanged.size,
            failed = failed.size,
            firstFailed = failed.firstOrNull(),
            first = done.firstOrNull() ?: failed.firstOrNull()?.first,
            firstSaid = done.firstOrNull()?.let { said[it] },
            rehearsed = rehearsed,
            stopped = stopped,
        )
        val answered = done.map { it to JoinWent.Wrote } + unchanged.map { it to JoinWent.Unchanged } + apart.map { it to JoinWent.Apart }
        return answered.fold(counted) { now, (step, went) ->
            val saidOf = joins[step]
            if (step is FixStep.JoinAlbum && saidOf != null) now.withJoin(step, saidOf, went) else now
        }
    }

    // One line for the window: what was done, and what was not.
    fun summary(): String = tally().summary()
}

// How a run went, counted instead of listed, so a run of any length keeps a
// few numbers: what each kind of step did, the first step that failed and
// the first done or failed with the server's words for it. It says the same
// line as the run's FixOutcome.
data class FixTally(
    val removed: Int = 0,
    val retagged: Int = 0,
    val joined: Int = 0,
    val covered: Int = 0,
    val restored: Int = 0,
    val undone: Int = 0,
    val unchanged: Int = 0,
    val failed: Int = 0,
    val firstFailed: Pair<FixStep, String>? = null,
    val first: FixStep? = null,
    val firstSaid: String? = null,
    val rehearsed: Boolean = false,
    val stopped: Boolean = false,
    // Done joins whose answer did not say the song shows with its album: what
    // they did is give it the album's tags, not move it.
    val joinsGiven: Int = 0,
    // For each reason a joined album still shows apart, the albums (by their
    // lead's id) whose answers named it.
    val apart: Map<MergeReason, Set<String>> = emptyMap(),
    // Some answer could not say whether its album now shows as one: a join
    // that wrote and could not tell, or a reason this app does not know.
    val unsure: Boolean = false,
    // An unchanged join answered that its album still shows apart.
    val matched: Boolean = false,
) {
    // How many steps were done.
    val done: Int get() = removed + retagged + joined + covered + restored + undone

    // The tally with one more step, as it went.
    fun plus(step: FixStep, answer: StepAnswer): FixTally = when (answer) {
        is StepAnswer.Done -> {
            val counted = when (step) {
                is FixStep.Remove -> copy(removed = removed + 1)
                is FixStep.Retag -> copy(retagged = retagged + 1)
                is FixStep.JoinAlbum -> copy(joined = joined + 1)
                is FixStep.AddCover -> copy(covered = covered + 1)
                is FixStep.Restore -> copy(restored = restored + 1)
                is FixStep.Undo -> copy(undone = undone + 1)
            }
            val join = answer.join
            val said = if (step is FixStep.JoinAlbum && join != null) counted.withJoin(step, join, JoinWent.Wrote) else counted
            if (first == null) said.copy(first = step, firstSaid = answer.said) else said
        }
        is StepAnswer.Unchanged -> {
            val join = answer.join
            val said = if (step is FixStep.JoinAlbum && join != null) withJoin(step, join, JoinWent.Unchanged) else this
            said.copy(unchanged = unchanged + 1)
        }
        is StepAnswer.Apart -> if (step is FixStep.JoinAlbum) withJoin(step, answer.join, JoinWent.Apart) else this
        StepAnswer.Rehearsed -> copy(rehearsed = true)
        is StepAnswer.Failed -> copy(failed = failed + 1, firstFailed = firstFailed ?: (step to answer.words), first = first ?: step)
    }

    // The lines about albums that still show apart, which `summary` ends with,
    // for a window that shows them apart from the rest (the desktop's notice
    // keeps them in its details).
    fun afterWords(): String = afterList().joinToString(" ")

    // The same lines, one for each reason, for a window that sets them on lines of their own.
    fun afterList(): List<String> = afterLines(apart.mapValues { it.value.size }, unsure)

    // One line for the window: what was done, and what was not.
    fun summary(): String = summaryLines().joinToString(" ")

    // The summary in the lines a window can set apart: what was done and
    // what was not, then one line for each reason an album still shows apart.
    fun summaryLines(): List<String> {
        // Putting back one replaced file: the server says best what it did,
        // or why there is nothing to put back.
        val only = first.takeIf { done + failed == 1 }
        if (!rehearsed && only is FixStep.Restore && only.replaced) {
            firstSaid?.let { return listOf(it) }
            if (failed == 1) firstFailed?.let { return listOf(it.second) }
        }
        if (rehearsed) return listOf("The server only rehearsed this, because its library actions are in dry run. Nothing changed.")
        val parts = ArrayList<String>()
        if (removed > 0) parts += "removed ${countText(removed, "song", "songs")}"
        if (retagged > 0) parts += "changed the tags of ${countText(retagged, "song", "songs")}"
        if (joined > 0) parts += (if (joinsGiven == 0) JoinHead.Moved else JoinHead.Gave).words(joined)
        if (covered > 0) parts += "added ${countText(covered, "cover", "covers")}"
        if (restored > 0) parts += "put back ${countText(restored, "song", "songs")}"
        if (undone > 0) parts += "undid the changes to ${countText(undone, "song", "songs")}"
        val head = if (parts.isEmpty()) {
            if (unchanged > 0) (if (matched) JoinHead.Matched.words() else "Nothing needed changing.") else "Nothing was done."
        } else {
            parts.joinToString(", ").replaceFirstChar { it.titlecase(Locale.ROOT) } + "."
        }
        val stop = if (stopped) " Stopped before the end." else ""
        val miss = firstFailed?.let { (step, words) ->
            if (failed == 1) " ${step.title}: $words" else " ${countText(failed, "song", "songs")} could not be done, like ${step.title}: $words"
        }.orEmpty()
        return listOf("$head$stop$miss") + afterLines(apart.mapValues { it.value.size }, unsure)
    }
}

// What a join step's answer said about the song and its album: whether they
// now show as one on the server, and why not. A null merge: the server did
// not say (an older server). `unknownReason`: the server gave a reason word
// this app does not know, so `reason` is null though a reason was given.
data class JoinSaid(val merge: Merge?, val reason: MergeReason?, val unknownReason: Boolean = false)

// How a join step went, for what its answer says about the album.
enum class JoinWent {
    // It wrote the album's tags.
    Wrote,

    // Nothing needed changing.
    Unchanged,

    // The server would not do it: its album cannot become one there.
    Apart,
}

// The tally with one more join answered. An answer that says nothing about
// the album (an older server) changes nothing, so those runs read as they
// always did. Each reason counts every album that answered it; a "no" with
// no reason adds no line; a join that could not tell adds the general line
// only when it wrote, and a reason this app does not know adds it however
// the join went.
internal fun FixTally.withJoin(step: FixStep.JoinAlbum, said: JoinSaid, went: JoinWent): FixTally {
    val merge = said.merge ?: return this
    val wrote = went == JoinWent.Wrote
    val reason = said.reason.takeIf { merge == Merge.No }
    val unsureNow = when (merge) {
        Merge.Yes -> false
        Merge.Unknown -> wrote
        Merge.No -> reason == null && said.unknownReason
    }
    return copy(
        joinsGiven = if (wrote && merge != Merge.Yes) joinsGiven + 1 else joinsGiven,
        apart = if (reason == null) apart else apart + (reason to (apart[reason].orEmpty() + step.like)),
        unsure = unsure || unsureNow,
        matched = matched || (went == JoinWent.Unchanged && merge == Merge.No),
    )
}

// How one step went.
sealed interface StepAnswer {
    // Done, with the server's own words for it when it gave any, and what a
    // join said about the album.
    data class Done(val said: String?, val join: JoinSaid? = null) : StepAnswer

    // Nothing needed changing.
    data class Unchanged(val join: JoinSaid? = null) : StepAnswer

    // A join the server would not do because its album cannot become one
    // there (its songs are in different libraries); not a failure.
    data class Apart(val join: JoinSaid) : StepAnswer

    // The server only rehearsed it.
    data object Rehearsed : StepAnswer

    // Not done, in the server's words or the failure's.
    data class Failed(val words: String) : StepAnswer
}

// Sends one step through `send`, which asks the server and answers as it
// did, and says how it went; an exception is the step's failure, in its
// words.
suspend fun sendStep(step: FixStep, send: suspend (FixStep) -> LibraryActionResult, failure: (Throwable) -> String): StepAnswer =
    try {
        val answer = send(step)
        val join = answer.joinSaid(step)
        when (answer.outcome) {
            LibraryActionState.Applied -> StepAnswer.Done(answer.detail?.takeIf(String::isNotBlank), join)
            LibraryActionState.Rehearsed -> StepAnswer.Rehearsed
            // Skipped with nothing to change is not a failure: the server
            // says so (`unchanged`), or, from a server that does not, the
            // song already says it or the cover is there. Nor is a join
            // whose album's songs are in different libraries: the run's
            // after-line says that.
            LibraryActionState.Skipped -> when {
                answer.unchanged || answer.detail.isNothingToDo() -> StepAnswer.Unchanged(join)
                join != null && join.merge == Merge.No && join.reason == MergeReason.Libraries -> StepAnswer.Apart(join)
                else -> StepAnswer.Failed(answer.words())
            }
            else -> StepAnswer.Failed(answer.words())
        }
    } catch (e: Throwable) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        StepAnswer.Failed(failure(e))
    }

// Runs steps one after another through `send`, which asks the server and
// answers as it did; an exception is that step's failure, in its words.
// `progress` hears how many are done; `stop` ends the run between steps.
suspend fun runFix(
    steps: List<FixStep>,
    send: suspend (FixStep) -> LibraryActionResult,
    progress: (done: Int, total: Int) -> Unit = { _, _ -> },
    stop: () -> Boolean = { false },
    failure: (Throwable) -> String = { it.message ?: "something went wrong" },
): FixOutcome {
    val done = ArrayList<FixStep>()
    val unchanged = ArrayList<FixStep>()
    val failed = ArrayList<Pair<FixStep, String>>()
    val said = HashMap<FixStep, String>()
    val joins = HashMap<FixStep, JoinSaid>()
    val apart = ArrayList<FixStep>()
    var rehearsed = false
    var stopped = false
    progress(0, steps.size)
    for ((index, step) in steps.withIndex()) {
        if (stop()) {
            stopped = true
            break
        }
        when (val answer = sendStep(step, send, failure)) {
            is StepAnswer.Done -> {
                done += step
                answer.said?.let { said[step] = it }
                answer.join?.let { joins[step] = it }
            }
            StepAnswer.Rehearsed -> rehearsed = true
            is StepAnswer.Unchanged -> {
                unchanged += step
                answer.join?.let { joins[step] = it }
            }
            is StepAnswer.Apart -> {
                apart += step
                joins[step] = answer.join
            }
            is StepAnswer.Failed -> failed += step to answer.words
        }
        progress(index + 1, steps.size)
    }
    return FixOutcome(done, unchanged, failed, rehearsed, stopped, said, joins, apart)
}

// What a join answer said about the song and its album, for a join step.
private fun LibraryActionResult.joinSaid(step: FixStep): JoinSaid? =
    if (step is FixStep.JoinAlbum && merge != null) JoinSaid(merge, mergeWhy, unknownReason = !mergeReason.isNullOrBlank() && mergeWhy == null) else null

private fun LibraryActionResult.words(): String = detail?.takeIf(String::isNotBlank) ?: "the server said $state"

private val NothingToDo = listOf("nothing to change", "already", "picture of its own", "has a picture")

internal fun String?.isNothingToDo(): Boolean {
    val text = this?.lowercase(Locale.ROOT) ?: return false
    return NothingToDo.any { it in text }
}
