package app.winters.octo.playback

internal const val COLD_RESUME_LIMIT = 50

// Picks a shuffled cold-start resumption batch when there is no saved queue:
// offline rides only pick downloaded/local tracks so playback never stalls on network;
// online rides pick from the library (falling back to offline tracks if empty).
internal suspend fun selectColdResumeIds(
    online: Boolean,
    offlineIds: suspend () -> List<String>,
    libraryIds: suspend () -> List<String>,
): List<String> {
    if (!online) return offlineIds()
    return libraryIds().ifEmpty { offlineIds() }
}
