package app.winters.octo.playlists

// The last picture drawn or read for each list, kept as the stand-in a
// bigger cover of the same list shows until its own is drawn. Kept by
// size: at most `capKb` in all, the picture used longest ago going first.
// A picture over a quarter of the cap is not kept (the list keeps the
// stand-in it had), so one big picture never empties the store, and the
// picture put last is always kept. Safe across threads.
internal class StandIns<P : Any>(private val capKb: Int, private val sizeKb: (P) -> Int) {
    private val pictures = LinkedHashMap<String, P>(16, 0.75f, true)
    private var totalKb = 0

    operator fun get(key: String): P? = synchronized(pictures) { pictures[key] }

    fun put(key: String, picture: P) {
        val kb = sizeKb(picture)
        if (kb > capKb / 4) return
        synchronized(pictures) {
            pictures.put(key, picture)?.let { totalKb -= sizeKb(it) }
            totalKb += kb
            val oldest = pictures.entries.iterator()
            while (totalKb > capKb) {
                val entry = oldest.next()
                // The picture just put is the newest, so the loop ends before it.
                if (entry.key == key) break
                totalKb -= sizeKb(entry.value)
                oldest.remove()
            }
        }
    }

    // What the kept pictures hold, in KB.
    val keptKb: Int get() = synchronized(pictures) { totalKb }
}
