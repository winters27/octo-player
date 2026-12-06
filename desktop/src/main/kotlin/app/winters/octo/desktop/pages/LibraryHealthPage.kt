package app.winters.octo.desktop.pages

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import app.winters.octo.design.ControlHeight
import app.winters.octo.design.Corner
import app.winters.octo.design.DesktopType
import app.winters.octo.design.GlazeCapsule
import app.winters.octo.design.IconSize
import app.winters.octo.design.MenuRow
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.PageSize
import app.winters.octo.design.ProgressRing
import app.winters.octo.design.RowHeight
import app.winters.octo.design.Separator
import app.winters.octo.design.Space
import app.winters.octo.design.Txt
import app.winters.octo.design.hoverLift
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.health.HealthModel
import app.winters.octo.desktop.health.healthColumns
import app.winters.octo.desktop.health.healthRows
import app.winters.octo.desktop.nav.Visit
import app.winters.octo.desktop.runFix
import app.winters.octo.design.Spinner
import app.winters.octo.desktop.ui.LoadingLine
import app.winters.octo.desktop.ui.readLine
import app.winters.octo.desktop.ui.readingAgain
import app.winters.octo.desktop.ui.PageSide
import app.winters.octo.desktop.ui.ChoiceButton
import app.winters.octo.desktop.ui.PageHeader
import app.winters.octo.desktop.ui.PageTitle
import app.winters.octo.desktop.ui.SongTable
import app.winters.octo.desktop.ui.rememberListState
import app.winters.octo.health.CheckWords
import app.winters.octo.health.CrossLibraryIndex
import app.winters.octo.health.FixStep
import app.winters.octo.health.HEALTH_ALL_CLEAR
import app.winters.octo.health.Refusal
import app.winters.octo.subsonic.AlbumRule
import app.winters.octo.health.HealthCheck
import app.winters.octo.health.HealthReport
import app.winters.octo.health.LOOK_UP_TAGS
import app.winters.octo.health.PERSONAL_ONLY_FIX_NOTE
import app.winters.octo.health.RECENTLY_REMOVED
import app.winters.octo.health.SubsonicHealth
import app.winters.octo.health.UNDO_LAST_CHANGE
import app.winters.octo.health.checkWords
import app.winters.octo.health.countLabel
import app.winters.octo.health.countText
import app.winters.octo.health.fillsFromAlbum
import app.winters.octo.health.fixAllLabel
import app.winters.octo.health.noLoneWord
import app.winters.octo.health.overview
import app.winters.octo.health.refusalFor
import app.winters.octo.health.title
import app.winters.octo.desktop.health.isCrossLibrary
import app.winters.octo.subsonic.ActionsRead
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.actionsOrNull
import app.winters.octo.desktop.system.DesktopServices

// Library health: what is worth fixing in the library's files, and the
// fixes. The checks that found something are listed with their counts; the
// one picked says what it means and, when the server can fix it, offers to
// fix them all, showing every change before it is made. Its songs fill the
// table below, where they play, open their menu and show their folder like
// any other list, and their menu has the fixes for one song. Every fix is
// said after in the notice line, with Undo. Nothing here rates a song: on
// some servers a low rating deletes it.
@Composable
fun LibraryHealthPage(app: AppState, visit: Visit) {
    val list = rememberListState(app.navigator, visit)
    val health = app.health
    LaunchedEffect(app.connection) { health.askServer() }
    WithLibrary(app) { index ->
        LaunchedEffect(index) { health.check(index.songs, index.albums) }
        val report = health.report ?: return@WithLibrary Column(Modifier.padding(start = PageSide, end = PageSide, top = Space.Xxl)) {
            PageTitle("Library health")
            LoadingLine("Checking your library")
        }
        val check = health.shown
        val rule = health.actions?.albumRuleKind
        val cross = health.cross
        val rows = remember(report, check, rule, cross) { healthRows(report, check, rule, cross) }
        SongTable(
            app,
            rows.songs,
            healthColumns(check),
            list,
            id = "health:${check?.name ?: "none"}",
            number = { at, _ -> rows.numbers.getOrElse(at) { "" } },
            groupTitle = { at -> rows.titles[at] },
            groupDetail = { at -> rows.details[at] },
            menuExtra = { picked, close -> picked.singleOrNull()?.let { song -> songRows(app, health, report, check, song, close) } },
            // With no songs there is nothing to check, which is not the same as all clear.
            empty = {
                if (index.songs.isEmpty()) NothingHere("No songs to check yet", "Once your server has music, Octo looks it over here for second copies, split albums and missing tags.")
                else NothingHere("Everything looks right", HEALTH_ALL_CLEAR)
            },
        ) {
            item(key = "title") { HealthHeader(app, health, report, check, index.songs) }
            if (check != null) item(key = "about") { About(app, health, report, check, index.songs) }
        }
    }
}

// The title with what was checked after it, then the control line: the
// check shown, with its count, opening the others that found something,
// and at the end the fixes for it, or how a fix is going while one
// runs (its ring filling as the downloads drawer's do, with Stop), and the
// server's trash.
@Composable
private fun HealthHeader(app: AppState, health: HealthModel, report: HealthReport<Song>, check: HealthCheck?, all: List<Song>) {
    val running = health.running
    // A fix's read of the library again shows in the same place.
    val reading = readingAgain(app)
    val trash = health.actions?.canRestore == true
    val fixes = remember(report, check, health.actions, running == null, all) { check?.let { fixesFor(app, health, report, it, all) } }
    PageHeader(
        "Library health",
        detail = report.overview(),
        filters = if (check == null) null else ({
            ChoiceButton(
                report.findings,
                check,
                { it.title() },
                { health.picked = it },
                detail = { "%,d".format(report.count(it)) },
                words = "${check.title()} · ${"%,d".format(report.count(check))}",
            )
        }),
        actions = if (running == null && reading == null && fixes?.all == null && fixes?.lookUp == null && !trash) null else ({
            if (running != null) {
                ProgressRing(running.fraction, size = IconSize.Table)
                Txt(running.words, DesktopType.meta, OctoColors.TextSecondary, Modifier.widthIn(max = PageSize.RunningWords))
                if (running.stoppable) GlazeCapsule(null, "Stop", { health.stop() }, height = ControlHeight.L)
            } else if (reading != null) {
                Spinner(size = IconSize.Table)
                Txt(readLine(reading), DesktopType.meta.copy(fontFeatureSettings = "tnum"), OctoColors.TextSecondary, Modifier.widthIn(max = PageSize.RunningWords))
            } else {
                fixes?.all?.let { (label, open) -> GlazeCapsule(OctoIcons.Check, label, open, lit = true, height = ControlHeight.L) }
                fixes?.lookUp?.let { (label, open) -> GlazeCapsule(OctoIcons.Search, label, open, height = ControlHeight.L) }
                if (trash) HeaderIcon(OctoIcons.History, RECENTLY_REMOVED, { showTrash(app) })
            }
        }),
    )
}

// How many songs a bulk lookup takes at once: each is a fingerprint and a
// catalog search on the server, a few seconds apiece.
internal const val LOOKUP_BATCH = 25

// What the server can fix for a check, as the page offers it.
internal class CheckFixes(
    // The button that fixes them all, and what it opens; null when the
    // server cannot.
    val all: Pair<String, () -> Unit>?,
    // A second button: looking up the songs a fill cannot reach.
    val lookUp: Pair<String, () -> Unit>?,
)

internal fun personalFixCounts(
    check: HealthCheck,
    report: HealthReport<Song>,
    cross: CrossLibraryIndex = CrossLibraryIndex.None,
): Pair<Int, Int> = when (check) {
    HealthCheck.NoLength -> report.songs(check).size to 0
    HealthCheck.Duplicates -> {
        val personal = report.duplicates.count { set -> set.copies.all { it.octoPersonal } }
        personal to (report.duplicates.size - personal)
    }
    HealthCheck.SplitAlbums -> {
        val nonCross = report.splitAlbums.filterNot { it.isCrossLibrary(cross) }
        val personal = nonCross.count { album -> album.parts.all { p -> p.songs.all { it.octoPersonal } } }
        personal to (nonCross.size - personal)
    }
    else -> {
        val songs = report.songs(check)
        val personal = songs.count { it.octoPersonal }
        personal to (songs.size - personal)
    }
}

// `whileRunning`: the page's words ask what the server could fix, not whether a run is going, so they hold still while one runs; the header keeps the buttons away.
internal fun fixesFor(app: AppState, health: HealthModel, report: HealthReport<Song>, check: HealthCheck, all: List<Song>, whileRunning: Boolean = false): CheckFixes {
    val actions = health.actions
    if (actions == null || !fixesAsked(running = health.running != null, whileRunning = whileRunning)) return CheckFixes(null, null)
    val personalOnly = actions.personalOnly
    val rawSongs = report.songs(check)
    val songs = if (personalOnly && check != HealthCheck.NoLength) rawSongs.filter { it.octoPersonal } else rawSongs
    val lookUp = if (actions.canLookUp && actions.canEdit && songs.isNotEmpty()) {
        val batch = songs.take(LOOKUP_BATCH)
        "Look up ${if (songs.size > batch.size) "the first ${batch.size}" else countText(batch.size, "song", "songs")}" to { lookUpSongs(app, batch, check) }
    } else {
        null
    }
    return when (check) {
        HealthCheck.Duplicates -> {
            val groups = if (personalOnly) report.duplicates.filter { set -> set.copies.all { it.octoPersonal } } else report.duplicates
            CheckFixes(
                if (actions.canRemoveDuplicates && groups.isNotEmpty()) check.fixAllLabel(groups.size) to { askToFixDuplicates(app, groups) } else null,
                null,
            )
        }
        HealthCheck.SplitAlbums -> {
            // An album the server holds in two libraries cannot be joined.
            val joinable = report.splitAlbums.filterNot { it.isCrossLibrary(health.cross) }
                .let { list -> if (personalOnly) list.filter { album -> album.parts.all { p -> p.songs.all { it.octoPersonal } } } else list }
            CheckFixes(
                if (actions.canJoinAlbums && joinable.isNotEmpty()) check.fixAllLabel(joinable.size) to { askToJoinAlbums(app, joinable) } else null,
                null,
            )
        }
        HealthCheck.NoCover -> CheckFixes(if (actions.canAddCover && songs.isNotEmpty()) check.fixAllLabel(songs.size) to { askToAddCovers(app, songs) } else null, null)
        HealthCheck.NoLength -> {
            val upgrades = app.upgrades
            CheckFixes(if (upgrades?.canUpgrade == true && rawSongs.isNotEmpty()) check.fixAllLabel(rawSongs.size) to { upgrades.request(rawSongs) } else null, null)
        }
        HealthCheck.NoTrackNumber -> CheckFixes(null, lookUp)
        HealthCheck.NoYear, HealthCheck.NoGenre, HealthCheck.NoAlbumArtist -> {
            val fills = if (actions.canEdit && songs.isNotEmpty()) fillsFromAlbum(songs, all, check.tag!!, SubsonicHealth) else emptyList()
            CheckFixes(if (fills.isNotEmpty()) check.fixAllLabel(fills.size) to { askToFill(app, check, fills, songs.size) } else null, lookUp)
        }
    }
}

// What a check's page says: its findings' count (one reads "this song") and, for split
// albums, whether every one is kept apart by libraries (the by-hand line then sends the songs
// into one library).
internal fun aboutWords(
    check: HealthCheck,
    refusal: Refusal?,
    rule: AlbumRule?,
    fixable: Boolean,
    report: HealthReport<Song>,
    cross: CrossLibraryIndex,
    personalOnly: Boolean = false,
): CheckWords {
    val allCross = check == HealthCheck.SplitAlbums && report.splitAlbums.isNotEmpty() && report.splitAlbums.all { it.isCrossLibrary(cross) }
    val effectiveRefusal = if (personalOnly && check != HealthCheck.NoLength && refusal == null) {
        val (personalUnits, sharedUnits) = personalFixCounts(check, report, cross)
        if (personalUnits == 0 && sharedUnits > 0) Refusal.OwnerOnly else refusal
    } else {
        refusal
    }
    val effectiveFixable = fixable && effectiveRefusal == null
    return checkWords(check, effectiveRefusal, rule, effectiveFixable, count = report.count(check), crossLibrary = allCross)
}

// What the picked check means and what to do about it, in one paragraph:
// the server's fixes when it has them (the buttons are on the control
// line), else what to do by hand.
@Composable
private fun About(app: AppState, health: HealthModel, report: HealthReport<Song>, check: HealthCheck, all: List<Song>) {
    val fixes = remember(report, check, health.actions, health.running == null, all) { fixesFor(app, health, report, check, all, whileRunning = true) }
    val fixable = fixes.all != null || fixes.lookUp != null
    // A connection that is not Octo is known at once; for one that is, the
    // words wait for the read of what the user may do, at most its limit,
    // and say they could not tell after it. Every song here is the signed-in
    // server's, so the page never mixes.
    val read = if (app.connection?.isOcto == true) health.readSettled else ActionsRead.NotOcto
    if (read == null) return
    val refusal = refusalFor(check, read)
    val personalOnly = read.actionsOrNull?.personalOnly == true
    val about = aboutWords(check, refusal, read.actionsOrNull?.albumRuleKind, fixable, report, health.cross, personalOnly = personalOnly)
    val mixedPersonalNote = if (personalOnly && check != HealthCheck.NoLength && refusal == null) {
        val (personalUnits, sharedUnits) = personalFixCounts(check, report, health.cross)
        if (personalUnits > 0 && sharedUnits > 0) PERSONAL_ONLY_FIX_NOTE else null
    } else {
        null
    }
    val tip = if (fixable) "Right-click a song for the fixes for that song alone." else null
    AboutText(about, tip, mixedPersonalNote)
}

// The page's words: the meaning (with `tip`), who can fix it as a note of its own, and the
// by-hand line. A check with no who line has no note and no gap where one would be.
@Composable
internal fun AboutText(about: CheckWords, tip: String?, scopeNote: String? = null) {
    Column(Modifier.widthIn(max = PageSize.Reading).padding(bottom = Space.Xl), verticalArrangement = Arrangement.spacedBy(Space.S)) {
        val meaning = about.who?.let { about.primary.removeSuffix(" $it") } ?: about.primary
        Txt(listOfNotNull(meaning, tip).joinToString(" ").noLoneWord(), DesktopType.body, OctoColors.TextSecondary, maxLines = Int.MAX_VALUE)
        about.who?.let { FormNote(it.noLoneWord(), NoteKind.Lock, inset = Space.None) }
        scopeNote?.let { FormNote(it.noLoneWord(), NoteKind.Info, inset = Space.None) }
        about.hand?.let { Txt(it.noLoneWord(), DesktopType.meta, OctoColors.TextMuted, Modifier.padding(top = Space.Xs), maxLines = Int.MAX_VALUE) }
    }
}

// The page's own rows in a song's menu: the fixes for this song, and copy
// where the server keeps the file. Delete from disk is in every song menu.
private fun songRows(app: AppState, health: HealthModel, report: HealthReport<Song>, check: HealthCheck?, song: Song, close: () -> Unit): (@Composable ColumnScope.() -> Unit)? {
    val actions = health.actions
    val idle = health.running == null
    val personalOnly = actions?.personalOnly == true
    val path = song.path?.takeIf(String::isNotBlank)
    val group = report.duplicates.firstOrNull { set -> set.copies.any { it.id == song.id } }
    val split = report.splitAlbums.firstOrNull { album -> album.parts.any { part -> part.songs.any { it.id == song.id } } }
    val copies = idle && actions?.canRemoveDuplicates == true && group != null && (!personalOnly || group.copies.all { it.octoPersonal }) && check == HealthCheck.Duplicates
    val join = idle && actions?.canJoinAlbums == true && split != null && !split.isCrossLibrary(health.cross) && (!personalOnly || split.parts.all { p -> p.songs.all { it.octoPersonal } }) && check == HealthCheck.SplitAlbums
    val lookUp = idle && actions?.canLookUp == true && actions.canEdit && (!personalOnly || song.octoPersonal)
    val cover = idle && actions?.canAddCover == true && check == HealthCheck.NoCover && (!personalOnly || song.octoPersonal)
    val undo = idle && actions?.canEdit == true && song.id in health.changed
    if (path == null && !copies && !join && !lookUp && !cover && !undo) return null
    return {
        if (copies) {
            val best = group!!.best.id == song.id
            MenuRow(if (best) "Fix these copies" else "Keep this copy instead", {
                close()
                askToFixCopies(app, group, song)
            }, OctoIcons.Check)
        }
        if (join) MenuRow("Join this album", { close(); askToJoinAlbums(app, listOf(split!!)) }, OctoIcons.Album)
        if (lookUp) MenuRow(LOOK_UP_TAGS, { close(); lookUpSong(app, song, check) }, OctoIcons.Search)
        if (cover) MenuRow("Find a cover", { close(); app.runFix("Finding a cover", listOf(FixStep.AddCover(song.id, song.title)), check) }, OctoIcons.Album)
        if (undo) MenuRow(UNDO_LAST_CHANGE, { close(); app.runFix("Putting back", listOf(FixStep.Undo(song.id, song.title))) }, OctoIcons.History)
        if (path != null) {
            MenuRow("Copy file path", {
                runCatching { DesktopServices.clipboard.put(path) }
                close()
            }, OctoIcons.Folder)
        }
    }
}

// Whether the fixes are asked of the server's read at all: not while a run is going, for the
// header, whose buttons give way to the progress line; always for the page's words, which
// must not switch to the by-hand advice and back as a run starts and ends.
internal fun fixesAsked(running: Boolean, whileRunning: Boolean): Boolean = !running || whileRunning
