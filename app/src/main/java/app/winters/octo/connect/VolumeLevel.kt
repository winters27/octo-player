// The volume as a person sets it, with mute kept apart from it, the same rules every Octo app
// follows: a step down while muted stays muted, a step up while muted comes back at no more than
// 15%, and a level of zero counts as muted. The phone's own volume and the remote volume keys
// both go through these.
package app.winters.octo.connect

data class VolumeLevel(
    val level: Float,
    val muted: Boolean = level <= 0f,
    val comeBackTo: Float = level.takeIf { it > 0f } ?: DEFAULT_LEVEL,
) {
    fun set(volume: Float): VolumeLevel {
        val next = volume.coerceIn(0f, 1f)
        return if (next <= 0f) copy(level = 0f, muted = true) else VolumeLevel(next, muted = false, comeBackTo = next)
    }

    fun step(delta: Float): VolumeLevel = when {
        !muted -> set(level + delta)
        delta <= 0f -> this
        else -> VolumeLevel(minOf(comeBackTo.takeIf { it > 0f } ?: UNMUTE_FLOOR, UNMUTE_FLOOR), muted = false, comeBackTo = comeBackTo)
    }

    companion object {
        const val UNMUTE_FLOOR = 0.15f
        const val DEFAULT_LEVEL = 0.8f
        const val KEY_STEP = 0.05f
    }
}
