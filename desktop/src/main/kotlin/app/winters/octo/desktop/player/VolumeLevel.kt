// The volume as a person sets it, with mute kept apart from it: mute silences the sound and keeps
// the level to come back to, a level of zero counts as muted, and coming out of mute never lands
// on silence. Both players and every remote command go through these rules.
package app.winters.octo.desktop.player

data class VolumeLevel(
    val level: Float,
    val muted: Boolean = level <= 0f,
    val comeBackTo: Float = level.takeIf { it > 0f } ?: DEFAULT_LEVEL,
) {
    val heard: Float get() = if (muted) 0f else level

    fun set(volume: Float): VolumeLevel {
        val next = volume.coerceIn(0f, 1f)
        return if (next <= 0f) copy(level = 0f, muted = true) else VolumeLevel(next, muted = false, comeBackTo = next)
    }

    fun mute(on: Boolean): VolumeLevel = when {
        on -> copy(muted = true, comeBackTo = level.takeIf { it > 0f } ?: comeBackTo)
        level > 0f -> copy(muted = false)
        else -> copy(level = comeBackTo.takeIf { it > 0f } ?: UNMUTE_FLOOR, muted = false)
    }

    fun step(delta: Float): VolumeLevel = when {
        !muted -> set(level + delta)
        delta <= 0f -> this
        else -> {
            val back = minOf(comeBackTo.takeIf { it > 0f } ?: UNMUTE_FLOOR, UNMUTE_FLOOR)
            VolumeLevel(back, muted = false, comeBackTo = comeBackTo)
        }
    }

    companion object {
        const val UNMUTE_FLOOR = 0.15f
        const val DEFAULT_LEVEL = 0.8f
    }
}
