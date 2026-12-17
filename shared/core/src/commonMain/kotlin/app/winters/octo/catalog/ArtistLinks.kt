package app.winters.octo.catalog

import app.winters.octo.subsonic.ArtistRef
import app.winters.octo.subsonic.Song

// Keep the server's wording for a single artist, including a band's punctuation.
fun List<ArtistRef>.artistLine(fallback: String): String =
    if (size > 1) joinToString(", ") { it.name } else fallback

// An unlinked name still belongs in the picker. Only server ids identify duplicates.
fun Song.linkedArtists(): List<ArtistRef> {
    val seen = mutableSetOf<String>()
    return artists.filter { it.name.isNotBlank() && (it.id.isBlank() || seen.add(it.id)) }
        .ifEmpty { listOfNotNull(artistId?.takeIf(String::isNotBlank)?.let { ArtistRef(it, displayArtist ?: artist.orEmpty()) }) }
}
