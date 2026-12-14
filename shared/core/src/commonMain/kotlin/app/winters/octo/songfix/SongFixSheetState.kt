package app.winters.octo.songfix

import app.winters.octo.server.outsideMusicOf
import app.winters.octo.subsonic.AddToLibrary
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.FamilyRole
import app.winters.octo.subsonic.FixIssue
import app.winters.octo.subsonic.FixOrigin
import app.winters.octo.subsonic.PutBackInfo
import app.winters.octo.subsonic.ReloadMode
import app.winters.octo.subsonic.SONG_FIX_EXTENSION
import app.winters.octo.subsonic.STREAM_VERSIONS_EXTENSION
import app.winters.octo.subsonic.SongFixOptions
import app.winters.octo.subsonic.SongFixSnapshot
import app.winters.octo.subsonic.WrongVersionKind
import app.winters.octo.versions.StreamVersionsEvent
import app.winters.octo.versions.StreamVersionsSheetState
import app.winters.octo.versions.VersionsSong
import app.winters.octo.versions.on

const val SONG_FIX_EXTENSION_V1 = "$SONG_FIX_EXTENSION:1"
const val STREAM_VERSIONS_EXTENSION_V1 = "$STREAM_VERSIONS_EXTENSION:1"

const val SONG_FIX_POLL_INTERVAL_MS = 1200L
const val SONG_FIX_MAX_POLL_TICKS = 250

data class SongFixTarget(
    val songId: String,
    val title: String,
    val artist: String,
    val entryId: String? = null,
    val isFind: Boolean = false,
) {
    fun asVersionsSong(): VersionsSong = VersionsSong(
        entryId = entryId,
        songId = songId,
        title = title,
        artist = artist,
    )
}

enum class SongFixSubmitKind {
    PutBack,
    Replace,
    ManualPick,
    RequestFix,
}

data class SongFixReloadDecision(
    val songId: String,
    val shouldReload: Boolean,
    val preservePosition: Boolean,
    val reloadMode: ReloadMode,
    val revision: String? = null,
)

fun songFixReloadDecision(
    fixedSongId: String,
    currentlyPlayingSongId: String?,
    reloadMode: ReloadMode,
    revision: String? = null,
): SongFixReloadDecision {
    val active = fixedSongId.isNotBlank() && currentlyPlayingSongId == fixedSongId && reloadMode != ReloadMode.None
    return SongFixReloadDecision(
        songId = fixedSongId,
        shouldReload = active,
        preservePosition = reloadMode == ReloadMode.KeepPosition,
        reloadMode = reloadMode,
        revision = revision,
    )
}

fun SongFixSnapshot.reloadDecision(currentlyPlayingSongId: String?): SongFixReloadDecision =
    songFixReloadDecision(
        fixedSongId = id,
        currentlyPlayingSongId = currentlyPlayingSongId,
        reloadMode = reloadMode,
        revision = revision,
    )

fun offersSongFix(
    hasServerCopy: Boolean,
    isFind: Boolean,
    isLiveRadio: Boolean = false,
    familyMe: FamilyMe? = null,
    extensions: Set<String> = emptySet(),
): Boolean = offersSongFix(
    hasServerCopy = hasServerCopy,
    isFind = isFind,
    isLiveRadio = isLiveRadio,
    familyMe = familyMe,
    hasSongFixExtension = SONG_FIX_EXTENSION_V1 in extensions,
    hasStreamVersionsExtension = STREAM_VERSIONS_EXTENSION_V1 in extensions,
    savesOutside = outsideMusicOf(extensions).savesOutside,
)

// Whether Fix this song is offered. While the server does not save songs
// found online (`savesOutside` false) a library song keeps its details fix
// and a song found online only its stream versions, since every other fix
// fetches a copy.
fun offersSongFix(
    hasServerCopy: Boolean,
    isFind: Boolean,
    isLiveRadio: Boolean = false,
    familyMe: FamilyMe? = null,
    hasSongFixExtension: Boolean,
    hasStreamVersionsExtension: Boolean = false,
    savesOutside: Boolean,
): Boolean {
    if (isLiveRadio) return false
    if (!hasServerCopy && !isFind) return false
    val role = familyMe?.role
    if (role == FamilyRole.Kid) return false
    if (role == FamilyRole.Listener && familyMe.abilities.addToLibrary == AddToLibrary.SaveOnly) return false
    return when {
        hasServerCopy -> hasSongFixExtension
        isFind -> if (role == FamilyRole.Listener) false else (hasStreamVersionsExtension || (hasSongFixExtension && savesOutside))
        else -> false
    }
}

sealed interface SongFixSheetState {
    val target: SongFixTarget?
    val shouldPoll: Boolean

    data object Closed : SongFixSheetState {
        override val target: SongFixTarget? get() = null
        override val shouldPoll: Boolean get() = false
    }

    data class Offline(override val target: SongFixTarget) : SongFixSheetState {
        override val shouldPoll: Boolean get() = false
    }

    data class Loading(override val target: SongFixTarget) : SongFixSheetState {
        override val shouldPoll: Boolean get() = false
    }

    data class LoadFailed(
        override val target: SongFixTarget,
        val message: String,
        val retryable: Boolean = true,
    ) : SongFixSheetState {
        override val shouldPoll: Boolean get() = false
    }

    data class StreamVersions(
        override val target: SongFixTarget,
        val options: SongFixOptions?,
        val versions: StreamVersionsSheetState,
    ) : SongFixSheetState {
        override val shouldPoll: Boolean get() = false
    }

    data class Chooser(
        override val target: SongFixTarget,
        val options: SongFixOptions,
        val selectedIssue: FixIssue? = null,
        val selectedMismatch: WrongVersionKind? = null,
        val requestNote: String = "",
        val submitting: Boolean = false,
        val submittingKind: SongFixSubmitKind? = null,
        val errorMessage: String? = null,
    ) : SongFixSheetState {
        override val shouldPoll: Boolean get() = false

        val putBack: PutBackInfo?
            get() = options.putBack?.takeIf { it.available }

        val canPutBack: Boolean
            get() = putBack != null && !submitting

        val isAudioIssue: Boolean
            get() = selectedIssue != null && selectedIssue != FixIssue.Metadata

        val canSubmitReplace: Boolean
            get() = !submitting && options.canReplace && isAudioIssue

        val canSubmitManualPick: Boolean
            get() = !submitting && options.canPickManually && isAudioIssue

        val canSubmitRequestFix: Boolean
            get() = !submitting && !options.canReplace && options.canRequestFix && isAudioIssue

        val showsMismatchChips: Boolean
            get() = selectedIssue == FixIssue.WrongVersion

        val showsMetadataPaths: Boolean
            get() = selectedIssue == FixIssue.Metadata

        val hasAnyAudioAction: Boolean
            get() = options.canReplace || options.canRequestFix || options.canPickManually

        val hasAnyAction: Boolean
            get() = putBack != null || hasAnyAudioAction || options.canEditMetadata || options.metadataPaths.anyAvailable
    }

    data class Working(
        override val target: SongFixTarget,
        val options: SongFixOptions,
        val snapshot: SongFixSnapshot,
        val pollCount: Int = 0,
        val connectionLost: Boolean = false,
    ) : SongFixSheetState {
        override val shouldPoll: Boolean
            get() = snapshot.isActive &&
                pollCount < SONG_FIX_MAX_POLL_TICKS &&
                (!snapshot.fixId.isNullOrBlank() || target.songId.isNotBlank())
    }

    data class ManualPick(
        override val target: SongFixTarget,
        val options: SongFixOptions,
        val snapshot: SongFixSnapshot,
        val searchId: String,
    ) : SongFixSheetState {
        override val shouldPoll: Boolean get() = false
    }

    data class RequestSent(
        override val target: SongFixTarget,
        val options: SongFixOptions,
        val snapshot: SongFixSnapshot,
    ) : SongFixSheetState {
        override val shouldPoll: Boolean get() = false
    }

    data class Done(
        override val target: SongFixTarget,
        val options: SongFixOptions,
        val snapshot: SongFixSnapshot,
        val wasPutBack: Boolean = false,
    ) : SongFixSheetState {
        override val shouldPoll: Boolean get() = false

        fun reloadDecision(currentlyPlayingSongId: String?): SongFixReloadDecision =
            snapshot.reloadDecision(currentlyPlayingSongId)
    }

    data class NotFound(
        override val target: SongFixTarget,
        val options: SongFixOptions,
        val snapshot: SongFixSnapshot,
    ) : SongFixSheetState {
        override val shouldPoll: Boolean get() = false
    }

    data class Failed(
        override val target: SongFixTarget,
        val options: SongFixOptions,
        val snapshot: SongFixSnapshot?,
        val message: String,
    ) : SongFixSheetState {
        override val shouldPoll: Boolean get() = false
    }
}

sealed interface SongFixEvent {
    data class Open(val target: SongFixTarget, val online: Boolean = true) : SongFixEvent

    data class OpenStreamFallback(val target: SongFixTarget) : SongFixEvent

    data class OptionsLoaded(val options: SongFixOptions) : SongFixEvent

    data class OptionsFailed(val message: String, val retryable: Boolean = true) : SongFixEvent

    data object Retry : SongFixEvent

    data class SelectIssue(val issue: FixIssue) : SongFixEvent

    data class SelectMismatch(val mismatch: WrongVersionKind?) : SongFixEvent

    data class UpdateRequestNote(val note: String) : SongFixEvent

    data object StartPutBack : SongFixEvent

    data object StartReplace : SongFixEvent

    data object StartManualPick : SongFixEvent

    data object StartRequestFix : SongFixEvent

    data class SubmitFailed(val message: String) : SongFixEvent

    data class SnapshotReceived(val snapshot: SongFixSnapshot) : SongFixEvent

    data object PollTick : SongFixEvent

    data object PollTransientError : SongFixEvent

    data object BackToChooser : SongFixEvent

    data class StreamVersions(val event: StreamVersionsEvent) : SongFixEvent

    data class EntryChanged(val entryId: String?) : SongFixEvent

    data object Close : SongFixEvent
}

fun SongFixSheetState.on(event: SongFixEvent): SongFixSheetState = when (event) {
    is SongFixEvent.Open ->
        if (event.online) SongFixSheetState.Loading(event.target) else SongFixSheetState.Offline(event.target)

    is SongFixEvent.OpenStreamFallback ->
        SongFixSheetState.StreamVersions(
            target = event.target,
            options = null,
            versions = StreamVersionsSheetState.Closed.on(StreamVersionsEvent.Open(event.target.asVersionsSong())),
        )

    SongFixEvent.Close ->
        if (this is SongFixSheetState.Closed) this else SongFixSheetState.Closed

    is SongFixEvent.OptionsLoaded -> {
        if (this !is SongFixSheetState.Loading) {
            this
        } else if (event.options.id.isNotBlank() && event.options.id != target.songId) {
            this
        } else if (event.options.origin == FixOrigin.Stream) {
            SongFixSheetState.StreamVersions(
                target = target,
                options = event.options,
                versions = StreamVersionsSheetState.Closed.on(StreamVersionsEvent.Open(target.asVersionsSong())),
            )
        } else {
            val active = event.options.activeFix
            if (active != null && active.isActive) {
                SongFixSheetState.Working(target = target, options = event.options, snapshot = active)
            } else {
                SongFixSheetState.Chooser(target = target, options = event.options)
            }
        }
    }

    is SongFixEvent.OptionsFailed ->
        if (this is SongFixSheetState.Loading) {
            SongFixSheetState.LoadFailed(target = target, message = event.message, retryable = event.retryable)
        } else {
            this
        }

    SongFixEvent.Retry -> when (this) {
        is SongFixSheetState.LoadFailed -> if (retryable) SongFixSheetState.Loading(target) else this
        is SongFixSheetState.Offline -> SongFixSheetState.Loading(target)
        is SongFixSheetState.StreamVersions -> {
            val next = versions.on(StreamVersionsEvent.Retry)
            if (next === versions) this else copy(versions = next)
        }
        else -> this
    }

    is SongFixEvent.SelectIssue ->
        if (this is SongFixSheetState.Chooser && !submitting) {
            copy(
                selectedIssue = event.issue,
                selectedMismatch = if (event.issue == FixIssue.WrongVersion) selectedMismatch else null,
                errorMessage = null,
            )
        } else {
            this
        }

    is SongFixEvent.SelectMismatch ->
        if (this is SongFixSheetState.Chooser && !submitting && selectedIssue == FixIssue.WrongVersion) {
            copy(selectedMismatch = event.mismatch, errorMessage = null)
        } else {
            this
        }

    is SongFixEvent.UpdateRequestNote ->
        if (this is SongFixSheetState.Chooser && !submitting) {
            copy(requestNote = event.note)
        } else {
            this
        }

    SongFixEvent.StartPutBack ->
        if (this is SongFixSheetState.Chooser && canPutBack) {
            copy(submitting = true, submittingKind = SongFixSubmitKind.PutBack, errorMessage = null)
        } else {
            this
        }

    SongFixEvent.StartReplace ->
        if (this is SongFixSheetState.Chooser && canSubmitReplace) {
            copy(submitting = true, submittingKind = SongFixSubmitKind.Replace, errorMessage = null)
        } else {
            this
        }

    SongFixEvent.StartManualPick -> when (this) {
        is SongFixSheetState.Chooser ->
            if (canSubmitManualPick) {
                copy(submitting = true, submittingKind = SongFixSubmitKind.ManualPick, errorMessage = null)
            } else {
                this
            }
        is SongFixSheetState.NotFound ->
            if (options.canPickManually) {
                SongFixSheetState.Chooser(
                    target = target,
                    options = options,
                    selectedIssue = snapshot.issue,
                    selectedMismatch = snapshot.mismatch,
                    submitting = true,
                    submittingKind = SongFixSubmitKind.ManualPick,
                )
            } else {
                this
            }
        is SongFixSheetState.Failed ->
            if (options.canPickManually) {
                SongFixSheetState.Chooser(
                    target = target,
                    options = options,
                    selectedIssue = snapshot?.issue,
                    selectedMismatch = snapshot?.mismatch,
                    submitting = true,
                    submittingKind = SongFixSubmitKind.ManualPick,
                )
            } else {
                this
            }
        else -> this
    }

    SongFixEvent.StartRequestFix ->
        if (this is SongFixSheetState.Chooser && canSubmitRequestFix) {
            copy(submitting = true, submittingKind = SongFixSubmitKind.RequestFix, errorMessage = null)
        } else {
            this
        }

    is SongFixEvent.SubmitFailed ->
        if (this is SongFixSheetState.Chooser && submitting) {
            copy(submitting = false, submittingKind = null, errorMessage = event.message)
        } else {
            this
        }

    is SongFixEvent.SnapshotReceived -> when (this) {
        is SongFixSheetState.Chooser -> {
            val matchesSong = event.snapshot.id.isBlank() || event.snapshot.id == target.songId
            if (!submitting || !matchesSong) {
                this
            } else {
                transitionFromSnapshot(
                    target = target,
                    options = options,
                    snapshot = event.snapshot,
                    pollCount = 0,
                    wasPutBack = submittingKind == SongFixSubmitKind.PutBack,
                    wasRequestFix = submittingKind == SongFixSubmitKind.RequestFix,
                )
            }
        }
        is SongFixSheetState.Working -> {
            val matchesSong = event.snapshot.id.isBlank() || event.snapshot.id == target.songId
            val currentFix = snapshot.fixId?.trim().orEmpty()
            val incomingFix = event.snapshot.fixId?.trim().orEmpty()
            val matchesFix = currentFix.isEmpty() || incomingFix.isEmpty() || incomingFix == currentFix
            if (!matchesSong || !matchesFix) {
                this
            } else {
                transitionFromSnapshot(
                    target = target,
                    options = options,
                    snapshot = event.snapshot,
                    pollCount = pollCount,
                    wasPutBack = false,
                    wasRequestFix = false,
                )
            }
        }
        else -> this
    }

    SongFixEvent.PollTick ->
        if (this is SongFixSheetState.Working && pollCount < SONG_FIX_MAX_POLL_TICKS) {
            copy(pollCount = pollCount + 1)
        } else {
            this
        }

    SongFixEvent.PollTransientError ->
        if (this is SongFixSheetState.Working) {
            copy(connectionLost = true)
        } else {
            this
        }

    SongFixEvent.BackToChooser -> when (this) {
        is SongFixSheetState.NotFound -> SongFixSheetState.Chooser(
            target = target,
            options = options,
            selectedIssue = snapshot.issue,
            selectedMismatch = snapshot.mismatch,
        )
        is SongFixSheetState.Failed -> SongFixSheetState.Chooser(
            target = target,
            options = options,
            selectedIssue = snapshot?.issue,
            selectedMismatch = snapshot?.mismatch,
        )
        else -> this
    }

    is SongFixEvent.StreamVersions ->
        if (this is SongFixSheetState.StreamVersions) {
            val next = versions.on(event.event)
            when {
                next === versions -> this
                next is StreamVersionsSheetState.Closed -> SongFixSheetState.Closed
                else -> copy(versions = next)
            }
        } else {
            this
        }

    is SongFixEvent.EntryChanged ->
        if (this is SongFixSheetState.StreamVersions) {
            val next = versions.on(StreamVersionsEvent.EntryChanged(event.entryId))
            when {
                next === versions -> this
                next is StreamVersionsSheetState.Closed -> SongFixSheetState.Closed
                else -> copy(versions = next)
            }
        } else {
            this
        }
}

private fun transitionFromSnapshot(
    target: SongFixTarget,
    options: SongFixOptions,
    snapshot: SongFixSnapshot,
    pollCount: Int,
    wasPutBack: Boolean,
    wasRequestFix: Boolean,
): SongFixSheetState {
    val searchId = snapshot.searchId?.trim()?.takeIf(String::isNotEmpty)
    return when {
        searchId != null -> SongFixSheetState.ManualPick(
            target = target,
            options = options,
            snapshot = snapshot,
            searchId = searchId,
        )
        snapshot.isActive -> SongFixSheetState.Working(
            target = target,
            options = options,
            snapshot = snapshot,
            pollCount = pollCount,
            connectionLost = false,
        )
        snapshot.isRequested || (wasRequestFix && snapshot.isDone) -> SongFixSheetState.RequestSent(
            target = target,
            options = options,
            snapshot = snapshot,
        )
        snapshot.isDone -> SongFixSheetState.Done(
            target = target,
            options = options,
            snapshot = snapshot,
            wasPutBack = wasPutBack,
        )
        snapshot.isNotFound -> SongFixSheetState.NotFound(
            target = target,
            options = options,
            snapshot = snapshot,
        )
        else -> SongFixSheetState.Failed(
            target = target,
            options = options,
            snapshot = snapshot,
            message = snapshot.detail?.trim()?.takeIf(String::isNotEmpty) ?: SongFixWords.FAILED_DETAIL,
        )
    }
}
