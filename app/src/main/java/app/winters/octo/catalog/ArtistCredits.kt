package app.winters.octo.catalog

import app.winters.octo.subsonic.ArtistRef
import app.winters.octo.subsonic.Song
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// A find already keeps the song's artist. A library copy keeps the album's id instead.
internal fun Song.artistCredits(storedId: String? = artistId, storedName: String = artist.orEmpty()): String {
    val credits = linkedArtists()
    if (credits.isEmpty()) return ""
    val only = credits.singleOrNull()
    if (only != null && only.id.isNotBlank() && only.id == storedId && only.name == storedName) return ""
    return Json.encodeToString(credits)
}

internal fun String.readCredits(): List<ArtistRef> = if (isEmpty()) emptyList() else Json.decodeFromString(this)

internal fun String.listedArtistLine(): String? = readCredits().takeIf { it.size > 1 }?.artistLine("")

// Only the row shown to the listener uses the full line. Matching keeps the original artist.
internal fun TrackEntity.withListedArtists(credits: String?): TrackEntity {
    if (credits.isNullOrEmpty() || !isFind(id)) return this
    val line = credits.listedArtistLine() ?: return this
    return if (line == artist) this else copy(artist = line)
}

// Take one copy's credits intact. Never combine native ids from different servers.
internal fun List<SourceTrackEntity>.creditsFor(source: String): List<ArtistRef> =
    filter { it.sourceId == source }.sortedBy { it.nativeId }
        .map { it.artistCredits.readCredits() }
        .maxWithOrNull(compareBy<List<ArtistRef>> { it.size }.thenBy { refs -> refs.count { it.id.isNotBlank() } })
        .orEmpty()
