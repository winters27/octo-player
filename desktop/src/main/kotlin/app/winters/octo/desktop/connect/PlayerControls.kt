// The transport as every button, key and system control reaches it: on this computer's player,
// or, while another device is controlled, on that device only. A press while controlling never
// starts music here; a Play here is the person's own play.
package app.winters.octo.desktop.connect

import app.winters.octo.desktop.player.DesktopPlayer
import app.winters.octo.desktop.player.RepeatMode

class PlayerControls(private val player: DesktopPlayer, private val connect: DesktopConnect) {
    val remote: Boolean get() = connect.routesControls

    fun togglePlay() {
        if (remote) return connect.togglePlay()
        if (!player.state.value.playing) connect.personPlayed(newList = false)
        player.togglePlay()
    }

    fun play() {
        if (remote) return connect.play()
        connect.personPlayed(newList = false)
        player.resume()
    }

    fun pause() = if (remote) connect.pause() else player.pause()

    fun stop() = if (remote) connect.pause() else player.pause()

    fun next() = if (remote) connect.next() else player.next()

    fun previous() = if (remote) connect.previous() else player.previous()

    fun seekTo(positionMs: Long) = if (remote) connect.seekTo(positionMs) else player.seekTo(positionMs)

    /** Moves the place in the song by [deltaMs]; false where there is no place to move (a station). */
    fun seekBy(deltaMs: Long): Boolean {
        if (remote) return connect.seekBy(deltaMs)
        if (player.state.value.live != null) return false
        player.seekTo((player.positionMs() + deltaMs).coerceAtLeast(0))
        return true
    }

    fun setShuffle(on: Boolean) = if (remote) connect.setShuffle(on) else player.setShuffle(on)

    fun setRepeat(mode: RepeatMode) {
        if (!remote) return player.setRepeat(mode)
        val now = connect.remoteNow.value?.device?.repeat?.let(ConnectExecutor::repeatOf) ?: return
        if (now != mode) connect.cycleRepeat()
    }
}
