// The part of a backup Settings > Playback > Devices gives: its two switches (Remote control,
// and Play separately, stored under pauseWhenElsewhere). The device name belongs to this phone
// and never goes into a backup; a backup without the switches leaves them as they are.
package app.winters.octo.backup

import app.winters.octo.connect.ConnectSettings

class RemoteControlSettingsBackup(private val settings: ConnectSettings) {
    fun saved(): RemoteControlBackup = settings.prefs.value.let { RemoteControlBackup(it.enabled, it.pauseWhenElsewhere) }

    fun restore(backup: Backup) {
        val switches = backup.remoteControl ?: return
        settings.setEnabled(switches.enabled)
        settings.setPauseWhenElsewhere(switches.pauseWhenElsewhere)
    }
}
