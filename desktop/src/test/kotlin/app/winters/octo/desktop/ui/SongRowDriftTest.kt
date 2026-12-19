package app.winters.octo.desktop.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Every list of songs is a SongTable, so its numbers, titles, lengths and
// library marks (at the end, before More) sit in the same columns everywhere.
// A list that makes its own song row, or draws the library mark itself,
// fails here. The import list shows files on their way in, not library
// songs, so it keeps its own row.
class SongRowDriftTest {
    private val ownRow = Regex("""fun\s+\w*(?:Song|Track)Row\s*\(""")

    private val allowed = setOf("SongTable.kt:SongRow", "ImportPage.kt:TrackRow")

    private fun sources(): List<File> =
        File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test
    fun onlySongTableMakesSongRows() {
        val rows = sources().flatMap { file ->
            ownRow.findAll(file.readText()).map { "${file.name}:${it.value.substringAfter("fun").substringBefore("(").trim()}" }.toList()
        }
        assertEquals(emptyList(), rows.filterNot { it in allowed }, "Show songs with SongTable")
    }

    // Search's ranked songs keep their own compact row, with the mark at its
    // end like the table's.
    @Test
    fun onlySongTableAndSearchsRankedSongsDrawTheLibraryMark() {
        val drawers = sources().filter { it.name != "FetchButton.kt" && it.readText().contains("LibraryMark(app") }.map { it.name }.sorted()
        assertEquals(listOf("SearchTopSongs.kt", "SongTable.kt"), drawers)
        val ranked = sources().first { it.name == "SearchTopSongs.kt" }.readText().substringAfter("fun RankedSong(")
        assertTrue(ranked.substringBefore("LibraryMark(app").contains("lengthText("), "the mark comes after the length")
    }

    @Test
    fun theCheckSeesTheSourceTree() {
        assertTrue(sources().any { it.name == "SongTable.kt" })
    }
}
