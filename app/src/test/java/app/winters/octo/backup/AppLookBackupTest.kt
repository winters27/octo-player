package app.winters.octo.backup

import app.winters.octo.player.PlayerPrefs
import app.winters.octo.theme.AppLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppLookBackupTest {
    @Test
    fun materialLookRoundTripsThroughBackup() {
        val encoded = encodeBackup(Backup(player = PlayerBackup(PlayerPrefs(), theme = "Octo", look = AppLook.Material.name)))
        val read = decodeBackup(encoded) as BackupRead.Read
        val player = requireNotNull(read.backup.player)
        assertEquals("Material", player.look)
        assertEquals(AppLook.Material, player.appLook(offered = true))
        assertEquals(AppLook.Octo, player.appLook(offered = false))
    }

    @Test
    fun octoLookRoundTripsThroughBackup() {
        val encoded = encodeBackup(Backup(player = PlayerBackup(PlayerPrefs(), theme = "Moss", look = AppLook.Octo.name)))
        val read = decodeBackup(encoded) as BackupRead.Read
        val player = requireNotNull(read.backup.player)
        assertEquals("Octo", player.look)
        assertEquals(AppLook.Octo, player.appLook(offered = true))
    }

    @Test
    fun missingOrUnknownLookDefaultsSafelyToOcto() {
        val oldBackup = encodeBackup(Backup(player = PlayerBackup(PlayerPrefs(), theme = "Dusk")))
        val readOld = decodeBackup(oldBackup) as BackupRead.Read
        assertNull(readOld.backup.player?.look)
        assertEquals(AppLook.Octo, readOld.backup.player?.appLook(offered = true))

        val unknownBackup = encodeBackup(Backup(player = PlayerBackup(PlayerPrefs(), theme = "Dusk", look = "FutureLook")))
        val readUnknown = decodeBackup(unknownBackup) as BackupRead.Read
        assertEquals("FutureLook", readUnknown.backup.player?.look)
        assertEquals(AppLook.Octo, readUnknown.backup.player?.appLook(offered = true))
    }
}
