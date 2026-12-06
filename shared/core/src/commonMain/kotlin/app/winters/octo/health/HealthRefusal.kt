package app.winters.octo.health

import app.winters.octo.subsonic.ActionsRead
import app.winters.octo.subsonic.LIBRARY_ACTION_COVER
import app.winters.octo.subsonic.LIBRARY_ACTION_JOIN_ALBUM
import app.winters.octo.subsonic.LIBRARY_ACTION_LOOKUP
import app.winters.octo.subsonic.LIBRARY_ACTION_REMOVE
import app.winters.octo.subsonic.LIBRARY_ACTION_RETAG
import app.winters.octo.subsonic.LIBRARY_ACTION_UNDO
import app.winters.octo.subsonic.SplitNote
import app.winters.octo.subsonic.UpgradeStatus

// Why a check's fix is not offered to the person looking at it, from what the
// server said they may do. The sentences are in HealthWords.kt.
sealed interface Refusal {
    // A listener: only the server's owner can fix these.
    data object OwnerOnly : Refusal

    // The server could not say who this is, or the read did not come.
    data object Unknown : Refusal

    // Signed in with an API key that names no user.
    data object NoUsername : Refusal

    // A listener where library actions are off.
    data object OffListener : Refusal

    // An admin who must change settings first; each flag is one thing in the way.
    data class AdminBlockers(val off: Boolean, val actionOff: Boolean, val notAllowed: Boolean, val rehearsal: Boolean) : Refusal

    data object CannotCovers : Refusal
    data object CannotTags : Refusal
    data object CannotRemove : Refusal

    // Better quality is on but no download source is ready; `sources` names the allowed ones.
    data class NoSource(val sources: String) : Refusal
    data class NoSourceListener(val sources: String) : Refusal

    data object NotListedListener : Refusal
    data object RehearsalListener : Refusal
    data object ActionOffListener : Refusal
}

// Why `check` cannot be fixed here, or null when its fix is offered (or the
// server is not Octo, which says nothing about fixing). The order: no
// username, then unknown or owner only, then an admin's blockers and what the
// server's actions lack, then a listener's. A read not answered, or failed,
// is Unknown: the caller waits for the read up to its own limit before
// asking. For songs with no length, a server that does not say whether
// Better quality is on is Unknown too.
fun refusalFor(check: HealthCheck, read: ActionsRead): Refusal? {
    val actions = when (read) {
        ActionsRead.NotOcto -> return null
        ActionsRead.NotRead, ActionsRead.Failed -> return Refusal.Unknown
        is ActionsRead.Read -> read.actions
    }
    if (!actions.named) return Refusal.NoUsername
    val length = check == HealthCheck.NoLength
    if (!length && !actions.personalEdits) {
        if (!actions.adminKnown) return Refusal.Unknown
        if (!actions.admin) return Refusal.OwnerOnly
    }
    if (actions.adminKnown && actions.admin) {
        val actionOff = when (check) {
            HealthCheck.Duplicates -> LIBRARY_ACTION_REMOVE !in actions.actions
            HealthCheck.NoLength -> actions.upgradeState == UpgradeStatus.Off
            else -> false
        }
        val blockers = Refusal.AdminBlockers(!actions.enabled, actionOff, !actions.allowed, actions.dryRun)
        if (blockers.off || blockers.actionOff || blockers.notAllowed || blockers.rehearsal) return blockers
        if (length && actions.upgradeState == UpgradeStatus.NoSource) return Refusal.NoSource(actions.upgradeSources)
        val have = actions.actions
        return when (check) {
            HealthCheck.NoCover -> if (LIBRARY_ACTION_COVER in have) null else Refusal.CannotCovers
            HealthCheck.SplitAlbums -> if (LIBRARY_ACTION_JOIN_ALBUM in have) null else Refusal.CannotTags
            HealthCheck.NoYear, HealthCheck.NoGenre, HealthCheck.NoAlbumArtist ->
                if (LIBRARY_ACTION_RETAG in have && LIBRARY_ACTION_UNDO in have) null else Refusal.CannotTags
            HealthCheck.NoTrackNumber ->
                if (LIBRARY_ACTION_LOOKUP in have && LIBRARY_ACTION_RETAG in have && LIBRARY_ACTION_UNDO in have) null else Refusal.CannotTags
            HealthCheck.Duplicates -> null
            HealthCheck.NoLength -> if (actions.upgradeState == null) Refusal.Unknown else null
        }
    }
    return listenerRefusal(check, actions)
}

private fun listenerRefusal(check: HealthCheck, actions: app.winters.octo.subsonic.LibraryActions): Refusal? {
    if (!actions.enabled) return Refusal.OffListener
    if (!actions.allowed) return Refusal.NotListedListener
    if (actions.dryRun) return Refusal.RehearsalListener
    val have = actions.actions
    return when (check) {
        HealthCheck.NoLength -> when (actions.upgradeState) {
            UpgradeStatus.On -> null
            UpgradeStatus.Off -> Refusal.ActionOffListener
            UpgradeStatus.NoSource -> Refusal.NoSourceListener(actions.upgradeSources)
            null -> Refusal.Unknown
        }
        HealthCheck.Duplicates -> if (LIBRARY_ACTION_REMOVE in have) null else Refusal.ActionOffListener
        HealthCheck.NoCover -> if (LIBRARY_ACTION_COVER in have) null else Refusal.CannotCovers
        HealthCheck.SplitAlbums -> if (LIBRARY_ACTION_JOIN_ALBUM in have) null else Refusal.CannotTags
        HealthCheck.NoYear, HealthCheck.NoGenre, HealthCheck.NoAlbumArtist ->
            if (LIBRARY_ACTION_RETAG in have && LIBRARY_ACTION_UNDO in have) null else Refusal.CannotTags
        HealthCheck.NoTrackNumber ->
            if (LIBRARY_ACTION_LOOKUP in have && LIBRARY_ACTION_RETAG in have && LIBRARY_ACTION_UNDO in have) null else Refusal.CannotTags
    }
}

// Albums the server found split across libraries, by their songs' ids on the
// server. A split album is cross-library when exactly one note's songs
// overlap its own; one that overlaps two notes takes none. Notes with a
// reason this app does not know are left out. Equal by its notes, so a page
// asks again only when they change.
data class CrossLibraryIndex(val notes: List<SplitNote> = emptyList()) {
    private val noteOf: Map<String, Int> by lazy {
        val owner = HashMap<String, Int>()
        notes.forEachIndexed { index, note ->
            if (note.crossLibrary) note.songs.forEach { owner.putIfAbsent(it, index) }
        }
        owner
    }

    // Whether an album with songs `serverIds` is one of the notes' albums.
    fun covers(serverIds: Iterable<String>): Boolean {
        if (notes.isEmpty()) return false
        val hit = HashSet<Int>()
        for (id in serverIds) noteOf[id]?.let(hit::add)
        return hit.size == 1
    }

    companion object {
        val None = CrossLibraryIndex()
    }
}
