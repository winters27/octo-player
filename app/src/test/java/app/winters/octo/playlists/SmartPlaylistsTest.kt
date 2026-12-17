package app.winters.octo.playlists

import app.winters.octo.catalog.PlaylistEntity
import app.winters.octo.listening.timed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// End-to-end Android Room + PlaylistSteps proof for read-only server playlists
// (smart playlists, file-backed playlists, and other users' public playlists).
@RunWith(RobolectricTestRunner::class)
class SmartPlaylistsTest {
    private suspend fun reconcileOnce(rig: SyncRig, server: SyncServer) {
        val all = server.client.playlists()
        val keep = importable(all, emptySet(), server.client.username)
        val marked = keep.associateBy { it.id }
        val readOnlyIds = keep.filter { isServerReadOnly(it, server.client.username) }.mapTo(HashSet()) { it.id }
        val kept = rig.db.userDao().serverPlaylists(server.sourceId).map { row ->
            val playlist = row.serverId?.let(marked::get) ?: return@map row
            val readOnly = playlist.id in readOnlyIds
            if (playlist.octoImport != row.octoImport) rig.db.userDao().markImport(row.id, playlist.octoImport)
            if (readOnly != row.serverReadOnly) rig.db.userDao().markServerReadOnly(row.id, readOnly)
            row.copy(octoImport = playlist.octoImport, serverReadOnly = readOnly)
        }
        val steps = planPlaylists(
            server = keep.map { ServerPlaylist(it.id, it.name, playlistStamp(it, server.client.username)) },
            others = all.mapTo(HashSet()) { it.id } - keep.mapTo(HashSet()) { it.id },
            linked = kept.mapNotNull { it.linked(ownRules = server.playlistSongs) },
            waiting = kept.filter { it.serverId == null }.map { it.id },
            deleted = emptySet(),
        )
        val counts = all.associate { it.id to it.songCount }
        steps.forEach { rig.steps.run(server, it, counts = counts, readOnlyIds = readOnlyIds) }
    }

    private fun SyncRig.serverIdsOf(playlistId: String): List<String> =
        db.strings(
            "SELECT i.serverSongId FROM playlist_item i JOIN playlist p ON p.id = i.playlistId AND i.itemSet = p.itemSet " +
                "WHERE p.id = ? ORDER BY i.ord, i.itemKey",
            playlistId,
        )

    @Test
    fun smartAndPublicPlaylistsSyncPullOnlyRefreshDynamicallyNeverPushAndDeleteCleanly() = timed(60) {
        SyncRig(PlaylistWorld(71, 10), playlistSongs = true).use { rig ->
            rig.library()
            // Local phone-only playlist with identical name and songs must NOT twin-link with smart playlist.
            rig.phonePlaylist(PlaylistEntity("local-twin", "Top Played", 1, 1), listOf("t1" to null), base = null)
            rig.server.add("smart-1", "Top Played", listOf("s1")).apply {
                readonly = true
                duration = 200
                omitReadonlyInGetPlaylist = true
            }
            rig.server.add("pub-1", "Alex Favorites", listOf("s2"), owner = "alex").apply {
                public = true
                duration = 210
            }
            val server = rig.serverOf(false)
            reconcileOnce(rig, server)

            val rows = rig.db.userDao().serverPlaylists(SOURCE)
            val smart = rows.first { it.serverId == "smart-1" }
            assertNotEquals("local-twin", smart.id)
            assertTrue(smart.serverReadOnly)
            assertFalse(smart.octoImport)
            assertNull(rig.db.userDao().playlistRow("local-twin")!!.serverId)
            assertEquals(listOf("s1"), rig.serverIdsOf(smart.id))

            val pub = rows.first { it.serverId == "pub-1" }
            assertTrue(pub.serverReadOnly)

            // ensureBase skips serverReadOnly playlists.
            rig.steps.ensureBase(server)
            assertTrue(rig.db.userDao().baseSeeded(SOURCE))

            // Fixed-limit smart playlist swaps songs while changed and songCount stay identical (only duration changes).
            rig.server.playlists.getValue("smart-1").apply {
                entries.clear()
                entries += "s3"
                duration = 315
            }
            reconcileOnce(rig, server)
            assertEquals(listOf("s3"), rig.serverIdsOf(smart.id))

            // Attempting to push a locally touched read-only playlist never sends server write calls and pulls instead.
            rig.db.userDao().renamePlaylist(smart.id, "Hacked", smart.updatedAt + 10)
            val editedSmart = rig.db.userDao().playlistRow(smart.id)!!
            val writesBefore = rig.server.changeCalls().size
            rig.steps.push(server, editedSmart)
            assertEquals(writesBefore, rig.server.changeCalls().size)
            assertEquals("Top Played", rig.db.userDao().playlistRow(smart.id)!!.name)

            // Deleting the smart playlist on the server deletes the local mirror cleanly.
            rig.server.playlists.remove("smart-1")
            reconcileOnce(rig, server)
            assertNull(rig.db.userDao().playlistRow(smart.id))

            // Unlinking clears serverReadOnly so a phone-only copy is never stuck read-only.
            rig.sets.unlinkPlaylist(pub.id)
            val unlinked = rig.db.userDao().playlistRow(pub.id)!!
            assertNull(unlinked.serverId)
            assertFalse(unlinked.serverReadOnly)
        }
    }

    @Test
    fun aWritablePlaylistThatBecomesReadOnlyNeverPushesPendingEdits() = timed(60) {
        SyncRig(PlaylistWorld(72, 10), playlistSongs = true).use { rig ->
            rig.library()
            rig.server.add("pl-flip", "Mix", listOf("s1")).apply { duration = 200 }
            val server = rig.serverOf(false)
            reconcileOnce(rig, server)
            val row = rig.db.userDao().serverPlaylists(SOURCE).first { it.serverId == "pl-flip" }
            assertFalse(row.serverReadOnly)

            // Local edit races with server flipping the playlist read-only.
            rig.db.userDao().renamePlaylist(row.id, "Offline Rename", row.updatedAt + 10)
            rig.server.playlists.getValue("pl-flip").apply {
                readonly = true
                entries += "s2"
                changes += 1
                duration = 400
            }
            val writesBefore = rig.server.changeCalls().size
            rig.steps.push(server, rig.db.userDao().playlistRow(row.id)!!)
            assertEquals(writesBefore, rig.server.changeCalls().size)
            val after = rig.db.userDao().playlistRow(row.id)!!
            assertTrue(after.serverReadOnly)
            assertEquals("Mix", after.name)
            assertEquals(listOf("s1", "s2"), rig.serverIdsOf(row.id))
        }
    }
}
