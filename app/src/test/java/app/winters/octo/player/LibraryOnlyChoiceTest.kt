package app.winters.octo.player

import app.winters.octo.server.OutsideMusic
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Library songs only: the person's choice keeps its stored name, so backups
// made before and after read the same, and a server with songs found online
// off turns it on without touching the choice.
class LibraryOnlyChoiceTest {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Test
    fun theChoiceKeepsItsStoredName() {
        assertTrue(json.decodeFromString(PlayerPrefs.serializer(), """{"libraryOnly":true}""").libraryOnlyChoice)
        val written = json.encodeToJsonElement(PlayerPrefs.serializer(), PlayerPrefs(libraryOnlyChoice = true)).jsonObject
        assertTrue(written.getValue("libraryOnly").jsonPrimitive.boolean)
        assertFalse("libraryOnlyChoice" in written)
    }

    @Test
    fun aServerWithSongsFoundOnlineOffHoldsItOn() {
        val open = PlayerPrefs()
        assertTrue(open.libraryOnly(OutsideMusic.Off))
        assertFalse(open.libraryOnly(OutsideMusic.StreamOnly))
        assertFalse(open.libraryOnly(OutsideMusic.Unreported))
        assertTrue(PlayerPrefs(libraryOnlyChoice = true).libraryOnly(OutsideMusic.StreamAndSave))
        assertEquals(false, open.libraryOnlyChoice)
    }
}
