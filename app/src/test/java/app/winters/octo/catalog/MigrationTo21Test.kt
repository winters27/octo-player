package app.winters.octo.catalog

import android.database.sqlite.SQLiteDatabase
import app.winters.octo.testing.OldSqlite
import app.winters.octo.testing.openTestCatalog
import app.winters.octo.testing.schemaFile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

// A version 20 library, made from Room's own schema for 20 with an existing
// linked playlist, upgrades to 21 through catalogSetup without losing rows
// and defaults serverReadOnly to false.
@RunWith(RobolectricTestRunner::class)
class MigrationTo21Test {
    private fun version20(dir: File): File {
        val file = File(dir, CATALOG_FILE)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            OldSqlite.schemaStatements(20).forEach(db::execSQL)
            val identity = Json.parseToJsonElement(schemaFile(20).readText()).jsonObject["database"]!!.jsonObject["identityHash"]!!.jsonPrimitive.content
            db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$identity')")
            db.execSQL("INSERT INTO playlist_meta (id, nextItemKey) VALUES (0, 3)")
            db.execSQL(
                "INSERT INTO playlist (id, name, createdAt, updatedAt, serverId, sourceId, syncedAt, syncedName, serverStamp, family, itemSet, baseSet, syncedSongsKept, upkeep, octoImport) " +
                    "VALUES ('p', 'Road', 1, 2, 'srv', 'server:h', 2, 'Road', 'a|1', 0, 0, 0, 1, 0, 1)",
            )
            db.execSQL("INSERT INTO playlist_item (playlistId, itemSet, trackId, relinkKey, ord, itemKey, serverSongId) VALUES ('p', 0, 'find:x', '', 0, 1, 'x')")
            db.version = 20
        }
        return file
    }

    @Test
    fun aVersion20LibraryUpgradesThroughTheAppsBuilderAndKeepsItsPlaylists() = runBlocking {
        val dir = Files.createTempDirectory("m21").toFile()
        version20(dir)
        val db = openTestCatalog(dir)
        val w = db.openHelper.writableDatabase
        w.query("PRAGMA user_version").use { it.moveToFirst(); assertEquals(CATALOG_VERSION, it.getInt(0)) }
        assertEquals(21, CATALOG_VERSION)
        val row = db.userDao().playlistRow("p")!!
        assertEquals("Road", row.name)
        assertEquals("srv", row.serverId)
        assertTrue(row.octoImport)
        assertFalse(row.serverReadOnly)
        db.userDao().markServerReadOnly("p", true)
        assertTrue(db.userDao().playlistRow("p")!!.serverReadOnly)
        w.query("SELECT trackId, serverSongId FROM playlist_item WHERE playlistId = 'p'").use {
            it.moveToFirst()
            assertEquals("find:x", it.getString(0))
            assertEquals("x", it.getString(1))
        }
        db.close()
    }
}
