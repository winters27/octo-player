package app.winters.octo.desktop.a11y

import app.winters.octo.desktop.player.wash.WashProbe
import java.util.concurrent.ConcurrentHashMap

// What a picture-taking test hears from the washes on screen (through
// LocalWashProbe): for each wash made and not yet let go, whether the
// latest frame it drew was at its full strength, and the alpha a wash was
// drawn at last. A frame shows each wash's latest draw, so a frame drawn
// while `full` holds shows every wash in full. A wash just made has drawn
// nothing yet, so a page change waits for its new wash by itself.
internal class WashFrames : WashProbe {
    private val washes = ConcurrentHashMap<Any, Boolean>()

    @Volatile var alpha = Float.NaN
        private set

    // Whether every wash on screen was last drawn at its full strength
    // (true with none on screen).
    val full: Boolean get() = washes.values.all { it }

    // How many washes are on screen.
    val count: Int get() = washes.size

    override fun made(wash: Any) {
        washes[wash] = false
    }

    override fun drew(wash: Any, alpha: Float, full: Boolean) {
        this.alpha = alpha
        washes[wash] = full
    }

    override fun gone(wash: Any) {
        washes.remove(wash)
    }
}
