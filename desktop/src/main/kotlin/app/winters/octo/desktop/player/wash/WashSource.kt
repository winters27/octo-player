package app.winters.octo.desktop.player.wash

import java.io.File

// What the full player's wash is made from: the tall loop's first frame
// while it shows (with the song's cover to fall back on), else the cover.
sealed interface WashSource {
    data class Cover(val coverId: String?) : WashSource
    data class Poster(val file: File, val coverId: String?) : WashSource
}

fun washSource(coverId: String?, poster: File?): WashSource =
    if (poster != null) WashSource.Poster(poster, coverId) else WashSource.Cover(coverId)
