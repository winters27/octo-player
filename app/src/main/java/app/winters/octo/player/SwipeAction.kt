package app.winters.octo.player

import app.winters.octo.i18n.OctoStrings

// What swiping a song row right does: puts it right after the song that
// is on, at the end of the queue, or nothing. Kept by name, as the other
// apps keep it.
enum class SwipeAction(private val labelKey: String, private val detailKey: String) {
    PlayNext("swipe.play_next", "swipe.play_next_detail"),
    AddToQueue("swipe.add_to_queue", "swipe.add_to_queue_detail"),
    Off("swipe.off", "swipe.off_detail"),
    ;

    val label: String get() = OctoStrings.t(labelKey)
    val detail: String get() = OctoStrings.t(detailKey)
}
