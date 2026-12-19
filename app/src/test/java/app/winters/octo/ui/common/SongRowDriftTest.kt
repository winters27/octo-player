package app.winters.octo.ui.common

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Every list draws its songs with SongRow or SongRowPlaces, so star, number,
// title, length and the status place sit in the same places everywhere. A
// list that lays out a song's title or length itself fails here.
class SongRowDriftTest {
    private val rowFiles = setOf("Items.kt", "SongTitle.kt", "SongLength.kt")

    private val nowPlayingFiles = setOf("PlayerOverlay.kt", "BottomBar.kt", "MaterialBar.kt")

    private val rowParts = listOf("SongTitle(", "LengthSlot(", "SourceMark(", "AddToLibraryButton(track")

    private fun sources(): List<File> =
        File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test
    fun onlyTheSharedRowLaysOutASongsTitleLengthOrStatus() {
        val drifted = sources()
            .filter { it.name !in rowFiles && it.name !in nowPlayingFiles }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { i, line ->
                    rowParts.firstOrNull { line.contains(it) && !line.trimStart().startsWith("fun ") }
                        ?.let { "${file.name}:${i + 1} uses $it" }
                }
            }
        assertEquals("Draw song rows with SongRow or SongRowPlaces", emptyList<String>(), drifted)
    }

    @Test
    fun theCheckSeesTheSourceTree() {
        assertTrue(sources().any { it.name == "Items.kt" && it.readText().contains("fun SongRow(") })
    }
}
