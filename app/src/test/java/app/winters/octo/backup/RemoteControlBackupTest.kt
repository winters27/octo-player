// What a backup takes from Settings > Playback > Remote control and puts back: the two switches,
// never this phone's own device name.
package app.winters.octo.backup

import app.winters.octo.connect.ConnectPrefs
import app.winters.octo.connect.ConnectSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RemoteControlBackupTest {
    @Test
    fun theTwoSwitchesGoIntoABackupAndComeBackButTheDeviceNameNever() {
        val here = ConnectSettings.inMemory(ConnectPrefs(enabled = false, pauseWhenElsewhere = false, deviceName = "Kitchen tablet"))
        val text = encodeBackup(Backup(remoteControl = RemoteControlSettingsBackup(here).saved()))
        assertFalse(text.contains("Kitchen tablet"))

        val read = (decodeBackup(text) as BackupRead.Read).backup
        val there = ConnectSettings.inMemory(ConnectPrefs(deviceName = "Pixel"))
        RemoteControlSettingsBackup(there).restore(read)
        assertEquals(ConnectPrefs(enabled = false, pauseWhenElsewhere = false, deviceName = "Pixel"), there.prefs.value)
    }

    @Test
    fun aBackupWithoutTheSwitchesLeavesThemAlone() {
        val settings = ConnectSettings.inMemory(ConnectPrefs(enabled = false))
        RemoteControlSettingsBackup(settings).restore(Backup())
        assertFalse(settings.prefs.value.enabled)
    }
}
