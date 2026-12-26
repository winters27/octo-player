package app.winters.octo.discovery

import app.winters.octo.subsonic.Album

// External playlists returned in Subsonic `search3` carry an id of the form
// `pl-{provider}-{externalId}` (e.g. `pl-deezer-14443550623`), where the
// provider segment is alphabetic so it cannot collide with a local Navidrome
// `pl-{id}` playlist id.
private val EXTERNAL_PLAYLIST_ID = Regex("^pl-[a-z]+-.+", RegexOption.IGNORE_CASE)

// Whether an id identifies an external streaming playlist (represented as a
// Subsonic album because `search3` has no playlist array).
fun isExternalPlaylistId(id: String): Boolean = EXTERNAL_PLAYLIST_ID.matches(id)

// Whether a `search3` album entry is an external playlist rather than an album.
fun Album.isExternalPlaylist(): Boolean =
    isExternalPlaylistId(id) || (isExternal && genre.equals("Playlist", ignoreCase = true))
