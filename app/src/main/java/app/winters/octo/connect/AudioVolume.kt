// The phone's media volume as another device sets it: the level the volume keys move, mute kept
// apart, and fixed-volume phones (some cars and docks) saying they cannot be changed.
package app.winters.octo.connect

import android.content.Context
import android.media.AudioManager
import app.winters.octo.playback.DeviceVolume
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map

class AudioVolume(context: Context, private val device: DeviceVolume) : PhoneVolume {
    private val audio = context.getSystemService(AudioManager::class.java)

    override val level: Float get() = device.level.value

    override val muted: Boolean get() = audio?.isStreamMute(AudioManager.STREAM_MUSIC) == true

    override val controllable: Boolean get() = audio?.isVolumeFixed == false

    override fun set(level: Float) = device.set(level)

    override fun setMuted(muted: Boolean) {
        audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0)
    }

    override fun changes(): Flow<Unit> = device.level.drop(1).map { }
}
