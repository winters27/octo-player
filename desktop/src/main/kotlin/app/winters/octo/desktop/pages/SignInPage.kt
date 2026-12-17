package app.winters.octo.desktop.pages

import app.winters.octo.i18n.OctoStrings
import androidx.compose.animation.AnimatedVisibility
import app.winters.octo.design.PopupHost
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.winters.octo.connection.AdvancedGroup
import app.winters.octo.connection.AdvancedRow
import app.winters.octo.connection.GatewayWords
import app.winters.octo.connection.PlainAsk
import app.winters.octo.connection.SignInWords
import app.winters.octo.connection.formatFingerprint
import app.winters.octo.connection.signInOpen
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.ControlHeight
import app.winters.octo.design.FrameSize
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.GlazeCapsule
import app.winters.octo.design.HorizonColumn
import app.winters.octo.design.HorizonMeasures
import app.winters.octo.design.HorizonPlan
import app.winters.octo.design.HorizonScene
import app.winters.octo.design.HorizonState
import app.winters.octo.design.HorizonTitle
import app.winters.octo.design.JoinedDivider
import app.winters.octo.design.JoinedPanel
import app.winters.octo.design.LocalFocusVisibility
import app.winters.octo.design.LocalReduceMotion
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoDuration
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.PopupPadding
import app.winters.octo.design.Space
import app.winters.octo.design.TextAction
import app.winters.octo.design.Txt
import app.winters.octo.design.WideButton
import app.winters.octo.design.crispPainter
import app.winters.octo.design.saidAfter
import app.winters.octo.design.scrollFades
import app.winters.octo.design.scrollbar
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.family.clipboardText
import app.winters.octo.desktop.server.CertificateQuestion
import app.winters.octo.desktop.server.ServerSecurity
import app.winters.octo.desktop.server.SignInOutcome
import app.winters.octo.desktop.server.SwitchOutcome
import app.winters.octo.desktop.server.TestOutcome
import app.winters.octo.desktop.server.familyPlatform
import app.winters.octo.desktop.settings.name
import app.winters.octo.desktop.system.OctopusBoxPainter
import app.winters.octo.subsonic.AuthMode
import app.winters.octo.subsonic.gateway.GatewayKind
import app.winters.octo.subsonic.shownAddress
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.math.roundToInt

// Signing in to a server, as on the phone: its address (with https or
// http in front), a username and password or an API key, a test of the
// connection, and the settings most servers never need under Advanced, in
// three groups. A certificate the system does not trust is asked about
// before anything is sent. A failure that met a sign-in page in front of
// the server opens its group, calls the failure out there and brings it into
// view.
//
// It fills the window, title bar and all: Octo's octopus on a planet's lit
// edge (HorizonScene), and on the planet the title and its line, the fields
// joined in one panel, the notes, the wide button with what the last try
// came to under it, the small ways, Advanced, and the other servers. The
// scene lies behind the scroll and moves with it. `above` is what shows
// under the title bar over the form (a banner); pop-ups frost the page
// through `backdrop`.
@Composable
fun SignInPage(app: AppState, backdrop: HazeState, above: @Composable () -> Unit = {}) {
    val form = app.signInForm
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val places = remember(form) { FormPlaces() }
    val calloutFocus = remember { CalloutFocus() }
    var content by remember { mutableStateOf<LayoutCoordinates?>(null) }
    // Which of test or sign-in ran last, to run again once a certificate is trusted.
    var again by remember { mutableStateOf<(() -> Unit)?>(null) }

    // Each try is tagged with the address it went to, so a sign-in page it
    // met counts only while that address is still the one typed.
    // Runs a request as the form's own: a later one, or a way out that
    // cancels it, is never undone by its end.
    fun runRequest(work: suspend () -> Unit) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                work()
            } finally {
                if (form.running === coroutineContext.job) {
                    form.busy = false
                    form.waiting = false
                    form.running = null
                }
            }
        }
        form.running = job
        job.start()
    }

    fun test() {
        if (!form.ready || app.switching != null) return
        again = ::test
        form.sending()
        form.busy = true
        form.waiting = false
        form.result = null
        runRequest {
            if (!form.findAddress(app.accounts)) return@runRequest
            val tried = form.attemptAddress
            when (val tested = app.accounts.test(form.request(), keptId = form.signsInAgainTo)) {
                is TestOutcome.Reached -> {
                    form.tried(tested.tried)
                    form.worked(tested.mode)
                    form.result = true to tested.facts.summary()
                }
                is TestOutcome.Failed -> {
                    form.result = form.failure(tested.message)
                    form.failed(tried, tested.gateway)
                    form.tried(tested.tried)
                    if (tested.certificate) form.askForCertificate()
                }
                is TestOutcome.Untrusted -> form.question = tested.question
            }
        }
    }

    fun signIn() {
        if (!form.ready || app.switching != null) return
        again = ::signIn
        form.sending()
        form.busy = true
        form.waiting = false
        form.result = null
        runRequest {
            if (!form.findAddress(app.accounts)) return@runRequest
            val tried = form.attemptAddress
            val kept = form.signsInAgainTo
            when (val done = if (kept != null) app.accounts.signInAgain(kept, form.request(), sameAccount = true) else app.accounts.signIn(form.request())) {
                is SignInOutcome.Done -> {
                    form.password = ""
                    form.apiKey = ""
                    app.signedIn(done.connection, done.note)
                }
                is SignInOutcome.Saved -> Unit
                is SignInOutcome.Failed -> {
                    form.result = form.failure(done.message)
                    form.failed(tried, done.gateway)
                    form.tried(done.tried)
                    if (done.certificate) form.askForCertificate()
                }
                is SignInOutcome.Untrusted -> form.question = done.question
            }
        }
    }

    // Signs up from an invite, or takes a sign-in from another device of
    // one's own, then signs in. Only a hand-over's redeem waits.
    fun go() {
        if (form.busy || app.switching != null) return
        if (form.invite != null && !form.inviteReady) return
        again = ::go
        form.sending()
        form.busy = true
        form.waiting = form.handOver != null && form.received == null
        form.result = null
        runRequest {
            val done = if (form.invite != null) signUpFromForm(app.accounts, form) else receiveFromForm(app.accounts, familyPlatform(app.os), form)
            done?.let { app.signedIn(it.connection, it.note) }
        }
    }

    // A sign-in from another device starts at once: there is nothing to type.
    LaunchedEffect(form.handOver) { if (form.handOver != null && form.handOverStep == null && form.result == null) go() }

    // The kept server's sign-in page shows as its kind, saved, without its
    // values.
    LaunchedEffect(form) { form.keptServer?.let { form.knowSavedGateway(it, app.accounts.savedGateway(it)) } }

    // Focus starts in the address, or in the secret when the server and who
    // signs in are already filled in. Requested inside JoinedPanel after layout
    // so BoxWithConstraints subcomposition has already attached the field.

    // The certificate question floats in the middle of the window. Closing
    // it any way but trusting counts as no.
    LaunchedEffect(form.question) {
        val asked = form.question ?: return@LaunchedEffect
        app.popups.showCentred(width = 420.dp) { close ->
            DisposableEffect(Unit) { onDispose { if (form.question === asked) form.distrust() } }
            TrustQuestion(
                asked,
                onTrust = {
                    form.question = null
                    close()
                    app.accounts.security.trust(asked.host, asked.pin)
                    again?.invoke()
                },
                onCancel = close,
            )
            LinkNote(form)
        }
    }

    // So does the question before plain http.
    LaunchedEffect(form.plainAsk) {
        val asked = form.plainAsk ?: return@LaunchedEffect
        app.popups.showCentred(width = 400.dp) { close ->
            DisposableEffect(Unit) { onDispose { if (form.plainAsk === asked) form.refusePlain() } }
            PlainQuestion(
                asked,
                onUse = {
                    form.usePlain()
                    close()
                    again?.invoke()
                },
                onCancel = close,
            )
            LinkNote(form)
        }
    }

    // The sign-in page group and the key row are brought into view from
    // here, outside Advanced, so closing it never ends a wait.
    val host = content?.let { CalloutHost(scroll, PageTopInset, it, settled = { true }, imeBottom = { 0 }, focus = calloutFocus, fade = PageFade) }
    CalloutEffect(form.calloutPending, host, { places.gateway }) { form.calloutShown() }
    CalloutEffect(form.keyPending, host, { places.key }) { form.keyShown() }
    CalloutEffect(form.certificatePending, host, { places.special }) { form.certificatePending = false }

    // While a question waits, the form steps back behind it.
    val asking by animateFloatAsState(if (form.asking) 0.35f else 1f, label = "asking")
    val density = LocalDensity.current
    val light = rememberHazeState()
    val scene = remember { HorizonState() }
    val octopus = remember { OctopusBoxPainter() }
    val come = rememberComingIn()
    val titleBar = with(density) { FrameSize.TitleBar.roundToPx() }
    // How far under the window's top the form's view starts: under the title
    // bar, and under a banner when one shows.
    var from by remember { mutableIntStateOf(titleBar) }
    val joining = form.invite != null || form.handOver != null
    val submit = { if (joining) go() else signIn() }
    val held = app.switching != null
    val (title, lines) = form.head
    CompositionLocalProvider(LocalCalloutHost provides host) {
        // Pop-ups over the page frost all of it.
        BoxWithConstraints(Modifier.fillMaxSize().hazeSource(backdrop)) {
            val plan = HorizonPlan(maxWidth, maxHeight, window = true, over =with(density) { (from - titleBar).toDp() })
            val measures = remember(form, title, plan, density.fontScale) { HorizonMeasures() }
            val tight = plan.short
            HorizonScene(scene, plan, octopus, "Octo", light, scrolled = { scroll.value }, mark = { come.mark.value }, busy = form.busy)
            Column(Modifier.fillMaxSize().padding(top = FrameSize.TitleBar)) {
                above()
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .onGloballyPositioned { from = titleBar + it.positionInParent().y.roundToInt() }
                        .alpha(asking)
                        .scrollbar(scroll)
                        .scrollFades(scroll, PageFade, eased = true)
                        .verticalScroll(scroll),
                ) {
                    HorizonColumn(
                        scene,
                        plan,
                        measures,
                        from = from,
                        end = with(density) { (if (tight) 4.dp else 28.dp).roundToPx() },
                        modifier = Modifier.fillMaxWidth().onGloballyPositioned { content = it },
                        spare = if (form.url == null) with(density) { ConnectionNoteRoom.roundToPx() } else 0,
                        head = { HorizonTitle(title, lines, plan, Modifier.comingIn(come.words, come)) },
                        form = {
                            Column(Modifier.fillMaxWidth().padding(top = if (tight) 12.dp else 30.dp).comingIn(come.fields, come)) {
                                JoinedPanel(light) {
                                    val startAtPassword = remember(form, joining) { form.startsAtPassword }
                                    LaunchedEffect(form, joining) {
                                        if (!(joining && startAtPassword)) {
                                            withFrameNanos { }
                                            runCatching { first.requestFocus() }
                                        }
                                    }
                                    JoinedFieldRow(
                                        SignInWords.SERVER_ADDRESS,
                                        OctoIcons.Globe,
                                        value = form.address,
                                        onChange = { if (!form.takeJoinLink(it, app.switching != null)) form.typeAddress(it) },
                                        placeholder = SignInWords.REQUIRED,
                                        after = { JoinedScheme(form.address, form.scheme, form::toggleScheme, enabled = !form.addressLocked) },
                                        onSubmit = submit,
                                        focus = if (startAtPassword) null else first,
                                        readOnly = form.addressLocked,
                                    )
                                    JoinedDivider()
                                    if (joining) JoinRows(form, submit) else SignInRows(form, submit, places, if (startAtPassword) first else null)
                                }
                                CompositionLocalProvider(LocalNoteRoom provides JoinedNoteRoom) {
                                    Notes {
                                        ConnectionNotes(form)
                                        JoinNote(form)
                                    }
                                    val top = Modifier.padding(top = if (tight) 10.dp else 16.dp)
                                    val arrow = crispPainter(OctoIcons.ArrowBack)
                                    when {
                                        form.invite != null -> WideButton(OctoStrings.t("join.desktop.sign_up"), ::go, top, enabled = form.inviteReady && !held, loading = form.busy, arrow = arrow)
                                        form.handOver != null -> if (!form.busy) WideButton(OctoStrings.t("signin.desktop.try_again"), ::go, top, enabled = !held, arrow = arrow)
                                        else -> WideButton(OctoStrings.t("signin.desktop.sign_in"), ::signIn, top, enabled = form.ready && !held, loading = form.busy, arrow = arrow)
                                    }
                                    Notes(Modifier.saidAfter(measures)) {
                                        ResultLine(form)
                                        LinkNote(form)
                                    }
                                }
                                SmallWays(form, held, ::test, Modifier.padding(top = if (tight) 8.dp else 12.dp))
                                AdvancedHead(form, places, Modifier.padding(top = if (tight) 0.dp else 14.dp))
                            }
                        },
                        groups = {
                            AdvancedGroups(
                                app,
                                form,
                                submit,
                                places,
                                replacingId = if (joining) null else form.signsInAgainTo,
                                url = form.handOver?.base?.toHttpUrlOrNull() ?: form.url,
                                home = form.homeUrl,
                            )
                        },
                        foot = { OtherServers(app) },
                    )
                }
            }
        }
    }
}

// The room the note on how the form connects takes once an address is typed.
private val ConnectionNoteRoom = 30.dp

// How the page comes in: the light with the octopus, then the words, then
// the fields, a beat apart, each rising a little; with motion reduced they
// only fade.
private class ComingIn(val still: Boolean) {
    val mark = Animatable(0f)
    val words = Animatable(0f)
    val fields = Animatable(0f)
}

@Composable
private fun rememberComingIn(): ComingIn {
    val still = LocalReduceMotion.current
    val come = remember { ComingIn(still) }
    LaunchedEffect(come) {
        listOf(come.mark to 0L, come.words to WORDS_AFTER_MS, come.fields to FIELDS_AFTER_MS).forEach { (part, after) ->
            launch {
                if (!still) delay(after)
                part.animateTo(1f, if (still) tween(OctoDuration.Neutral) else spring(dampingRatio = 1f, stiffness = 90f))
            }
        }
    }
    return come
}

private const val WORDS_AFTER_MS = 120L
private const val FIELDS_AFTER_MS = 220L

private fun Modifier.comingIn(part: Animatable<Float, *>, come: ComingIn): Modifier = graphicsLayer {
    alpha = part.value.coerceIn(0f, 1f)
    translationY = if (come.still) 0f else (1f - part.value) * 14.dp.toPx()
}

// A plain sign-in's joined rows: who signs in, unless the server already
// says (`username` false), the password or with API key the key in its place,
// and with `remember` whether Octo keeps it. The key row says where it is,
// for the scroll that brings it into view once it is asked for. A kept
// secret's empty field reads Unchanged.
@Composable
internal fun SignInRows(form: SignInForm, submit: () -> Unit, places: FormPlaces, focus: FocusRequester?, username: Boolean = true, remember: Boolean = true) {
    if (username) {
        JoinedFieldRow(
            SignInWords.USERNAME,
            OctoIcons.Artist,
            optional = form.useApiKey,
            value = form.username,
            onChange = {
                form.username = it
                form.result = null
            },
            placeholder = if (form.useApiKey) "" else SignInWords.REQUIRED,
            onSubmit = submit,
        )
        JoinedDivider()
    }
    if (form.useApiKey) {
        JoinedFieldRow(
            SignInWords.API_KEY,
            OctoIcons.Key,
            value = form.apiKey,
            onChange = {
                form.apiKey = it
                form.result = null
            },
            placeholder = if (form.keepsKey) SignInWords.UNCHANGED else SignInWords.REQUIRED,
            secret = true,
            onSubmit = submit,
            focus = focus,
            modifier = Modifier.onGloballyPositioned { places.key = it },
        )
    } else {
        JoinedFieldRow(
            SignInWords.PASSWORD,
            OctoIcons.Lock,
            value = form.password,
            onChange = {
                form.password = it
                form.result = null
            },
            placeholder = if (form.keepsPassword) SignInWords.UNCHANGED else SignInWords.REQUIRED,
            secret = true,
            onSubmit = submit,
            focus = focus,
        )
    }
    if (!remember) return
    JoinedDivider()
    JoinedSwitchRow(
        if (form.useApiKey) OctoStrings.t("signin.desktop.remember_key") else OctoStrings.t("signin.desktop.remember_password"),
        rememberCaption(form.rememberPassword),
        form.rememberPassword,
    ) { form.rememberPassword = it }
}

// The small ways under the wide button, on its right edge: testing the
// connection and pasting a family link (an invite, or a sign-in link from
// another device, copied anywhere); for a link, the way back out of it.
// Nothing leaves a link while its request commits.
@Composable
private fun SmallWays(form: SignInForm, held: Boolean, test: () -> Unit, modifier: Modifier) {
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            form.invite != null -> GlazeButton(OctoStrings.t("join.desktop.password_instead"), form::leaveLink, enabled = !form.committing, size = ButtonSize.Small)
            form.handOver != null -> GlazeButton("Cancel", form::leaveLink, enabled = !form.committing, size = ButtonSize.Small)
            else -> {
                GlazeButton(OctoStrings.t("signin.desktop.test"), test, enabled = form.ready && !held, size = ButtonSize.Small)
                GlazeButton(OctoStrings.t("signin.desktop.paste_link"), {
                    val text = clipboardText()
                    if (text == null || !form.takeJoinLink(text, held)) form.result = false to OctoStrings.t("signin.desktop.no_link")
                }, enabled = !held, size = ButtonSize.Small, icon = crispPainter(OctoIcons.Family))
            }
        }
    }
}

// The other servers kept here, under the form, to open one of them instead.
// One whose password is kept opens at once; otherwise the form fills in
// with it and asks for the password.
@Composable
private fun OtherServers(app: AppState) {
    val settings by app.settings.state.collectAsState()
    val shown = app.signInForm.url?.toString()
    val others = settings.servers.filter { it.address != shown || it.username != app.signInForm.username.trim() }
    if (others.isEmpty()) return
    // A sign-in open on the page (running, a question waiting, or a sign-up
    // or sealed sign-in held) is never replaced by another server's.
    val form = app.signInForm
    val open = signInOpen(form.busy, form.asking, form.received != null, form.signedUp != null)
    Column(Modifier.padding(top = 16.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Txt(if (app.switching != null) OctoStrings.t("signin.desktop.opening", "server" to app.switching?.name.orEmpty()) else OctoStrings.t("signin.desktop.other_servers"), OctoType.caption, OctoColors.TextMuted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), modifier = Modifier.padding(top = 4.dp)) {
            others.take(4).forEach { server ->
                TextAction(server.name, {
                    if (server.signedOut) {
                        app.fillSignIn(server)
                    } else {
                        app.switchTo(server.id) { outcome ->
                            when (outcome) {
                                is SwitchOutcome.NeedsPassword -> app.fillSignIn(outcome.server, outcome.note)
                                is SwitchOutcome.NeedsCertificate -> app.fillSignIn(outcome.server, outcome.words, certificate = true)
                                else -> Unit
                            }
                        }
                    }
                }, enabled = app.switching == null && !open)
            }
        }
    }
}

// The two lines under a fresh page's title. A no-break space keeps the
// second's last two words together, so where it wraps (Linux's wider faces at
// 130%) a line never ends on one word.
internal val SIGN_IN_INTRO: String get() = OctoStrings.t("signin.desktop.intro")
internal val SIGN_IN_KINDS: String get() = OctoStrings.t("signin.desktop.kinds")

// The line under Remember password, saying what the switch does as it is
// set, its last two words kept together the same way.
internal fun rememberCaption(on: Boolean): String =
    if (on) OctoStrings.t("signin.desktop.remember_on") else OctoStrings.t("signin.desktop.remember_off")

// How the connection travels, under the main card: across the internet
// unencrypted it is an error first (for an API key, the words that say the
// key itself travels as it is), then where it connects, behind a lock or an
// open lock.
@Composable
internal fun ColumnScope.ConnectionNotes(form: SignInForm) {
    val url = form.url ?: return
    if (form.insecure) {
        FormNote(
            if (form.useApiKey) SignInWords.API_KEY_IN_THE_OPEN else OctoStrings.t("signin.desktop.open_address"),
            NoteKind.Error,
        )
    }
    FormNote(OctoStrings.t("signin.desktop.connects_to", "address" to shownAddress(url)), if (url.isHttps) NoteKind.Lock else NoteKind.OpenLock)
}

// The line over the buttons: what the last try said, or, while the sign-in
// page group calls a failure out, the pointer that brings it into view.
@Composable
internal fun ResultLine(form: SignInForm) {
    if (form.showsCallout) {
        FormNote(GatewayWords.POINTER, NoteKind.Error, onClick = form::pointTo)
        return
    }
    val result = form.result ?: return
    val (ok, text) = result
    val seen = remember { BringIntoViewRequester() }
    var tall by remember { mutableStateOf(0) }
    val clear = with(LocalDensity.current) { PageFade.toPx() }
    LaunchedEffect(result, tall) { if (tall > 0) seen.bringIntoView(Rect(0f, 0f, 1f, tall + clear)) }
    FormNote(text, if (ok) NoteKind.Info else NoteKind.Error, Modifier.bringIntoViewRequester(seen).onSizeChanged { tall = it.height })
}

// The settings most servers never need, under their head: getting to the
// server (the sign-in page in front of it, its two fields once a kind is
// picked, and the home address), signing in (the Method, left out while
// joining, where the link decides), and special setups (custom headers and
// the client certificate, whose row resolves `replacingId`, `url` and `home`
// as the request does). Groups come in the shared order and fade in and out;
// Opened from its head, Advanced glides its scroll on until its first
// group's title and the top of its card show over the soft foot; closed, it
// glides back over the room the groups leave as they fade.
@Composable
internal fun Advanced(app: AppState, form: SignInForm, submit: () -> Unit, places: FormPlaces, replacingId: String?, url: HttpUrl?, home: HttpUrl?) {
    AdvancedHead(form, places)
    AdvancedGroups(app, form, submit, places, replacingId, url, home)
}

@Composable
private fun AdvancedHead(form: SignInForm, places: FormPlaces, modifier: Modifier = Modifier) {
    AdvancedHead(form.advancedOpen, modifier) {
        form.advancedOpen = !form.advancedOpen
        places.openedFromHead = form.advancedOpen
    }
}

@Composable
private fun AdvancedGroups(app: AppState, form: SignInForm, submit: () -> Unit, places: FormPlaces, replacingId: String?, url: HttpUrl?, home: HttpUrl?) {
    val host by rememberUpdatedState(LocalCalloutHost.current)
    val still = LocalReduceMotion.current
    val fade = advancedFade()
    val peek = with(LocalDensity.current) { (AdvancedPeek + (host?.fade ?: 0.dp)).roundToPx() }
    LaunchedEffect(form.advancedOpen) {
        if (!form.advancedOpen) {
            val scroll = host?.scroll ?: return@LaunchedEffect
            val groups = places.advanced?.takeIf { it.isAttached }?.size?.height ?: return@LaunchedEffect
            val target = (scroll.maxValue - groups).coerceAtLeast(0)
            if (!still && target < scroll.value) scroll.glideTo(target, fade)
            return@LaunchedEffect
        }
        if (!places.openedFromHead) return@LaunchedEffect
        places.openedFromHead = false
        if (form.calloutPending || form.keyPending || form.certificatePending) return@LaunchedEffect
        // The open groups are laid out by the next frame.
        withFrameNanos { }
        val at = host ?: return@LaunchedEffect
        val target = revealTarget(at.scroll, at.content, places.advanced, peek).coerceAtMost(at.scroll.maxValue)
        if (target <= at.scroll.value) return@LaunchedEffect
        if (still) at.scroll.scrollTo(target) else at.scroll.glideTo(target, fade)
    }
    AnimatedVisibility(form.advancedOpen, enter = fadeIn(advancedFade()), exit = fadeOut(advancedFade())) {
        val layout = form.layout
        Column(
            Modifier.fillMaxWidth().padding(top = Space.M).onGloballyPositioned { places.advanced = it },
            verticalArrangement = Arrangement.spacedBy(GroupGap),
        ) {
            layout.groups.forEach { group ->
                key(group.group) {
                    when (group.group) {
                        AdvancedGroup.GettingThere -> GettingThere(form, submit, group.rows, places)
                        AdvancedGroup.SigningIn -> SigningIn(form, layout.methods)
                        AdvancedGroup.SpecialSetups -> SpecialSetups(app, form, submit, group.rows, places, replacingId, url, home)
                    }
                }
            }
        }
    }
}

// How much of Advanced's first group shows once it is opened from its head:
// its title and the top of its card.
private val AdvancedPeek = 64.dp

// Where `scroll` goes so the top `peek` of Advanced's groups (at `groups`,
// in the scroll's child `content`) ends over the bottom of the view: never
// back from where the scroll is.
private fun revealTarget(scroll: ScrollState, content: LayoutCoordinates?, groups: LayoutCoordinates?, peek: Int): Int {
    if (content == null || groups == null || !content.isAttached || !groups.isAttached) return scroll.value
    val top = content.localPositionOf(groups, Offset.Zero).y
    return maxOf(scroll.value, (top + peek - scroll.viewportSize).roundToInt())
}

// The sign-in page in front of the server (Authentik, Authelia, a proxy's
// password, Cloudflare Access) and the home address. A failure that met the
// page shows as this group's error note, with the card ringed.
@Composable
private fun GettingThere(form: SignInForm, submit: () -> Unit, rows: List<AdvancedRow>, places: FormPlaces) {
    val joining = form.invite != null || form.handOver != null
    val saved = if (form.keepsSavedGateway) SignInWords.UNCHANGED else ""
    val labels = GatewayWords.fieldLabels(form.gatewayKind, form.detected)
    val error = form.result?.second?.takeIf { form.showsCallout }
    FormGroup(
        AdvancedGroup.GettingThere.title,
        outlined = form.showsCallout,
        place = { places.gateway = it },
        notes = {
            error?.let { FormNote(GatewayWords.inGroup(it), NoteKind.Error) }
            if (form.gatewayNeedsHttps) FormNote(GatewayWords.NEEDS_HTTPS, NoteKind.Error)
            form.gatewayHint?.let { FormNote(it) }
            if (joining && form.gatewayKind != GatewayKind.None) FormNote(GatewayWords.JOIN_HINT)
            FormNote(SignInWords.HOME_NOTE)
        },
    ) {
        rows.forEach { row ->
            key(row) {
                when (row) {
                    AdvancedRow.PageKind -> ChoiceFormRow(
                        GatewayWords.LABEL_SECTION,
                        GatewayKind.entries,
                        form.gatewayKind,
                        GatewayWords::kindLabel,
                        GatewayWords::kindHelper,
                        form::pickGateway,
                        description = if (form.gatewayKind == GatewayKind.None) GatewayWords.LABEL_CAPTION else null,
                    )
                    AdvancedRow.PageFirst -> FormFieldRow(
                        labels.first,
                        value = form.gatewayFirst,
                        onChange = form::typeGatewayFirst,
                        placeholder = saved.ifEmpty { SignInWords.REQUIRED },
                        onSubmit = submit,
                    )
                    AdvancedRow.PageSecond -> FormFieldRow(
                        labels.second,
                        value = form.gatewaySecond,
                        onChange = form::typeGatewaySecond,
                        placeholder = saved.ifEmpty { SignInWords.REQUIRED },
                        secret = true,
                        onSubmit = submit,
                    )
                    AdvancedRow.Home -> FormFieldRow(
                        SignInWords.HOME_ADDRESS,
                        optional = true,
                        value = form.home,
                        onChange = {
                            form.home = it
                            form.result = null
                        },
                        placeholder = SignInWords.HOME_PLACEHOLDER,
                        onSubmit = submit,
                    )
                    else -> Unit
                }
            }
        }
    }
}

// The Method: Normal, Legacy password or API key, each saying what it is for.
@Composable
private fun SigningIn(form: SignInForm, methods: List<AuthMode>) {
    FormGroup(AdvancedGroup.SigningIn.title) {
        ChoiceFormRow(
            SignInWords.METHOD,
            methods,
            form.mode,
            SignInWords::methodLabel,
            { SignInWords.methodHelper(it, form.takesApiKeys) },
            form::pickMethod,
        )
    }
}

// Custom headers, one row each, drawn keyed so a row's focus and Show stay
// with it. Add header puts the keyboard in the new row once it is on
// screen; a Remove from the keyboard gives the keyboard to Add header, and
// one with the mouse leaves nothing focused.
@Composable
private fun SpecialSetups(
    app: AppState,
    form: SignInForm,
    submit: () -> Unit,
    rows: List<AdvancedRow>,
    places: FormPlaces,
    replacingId: String?,
    url: HttpUrl?,
    home: HttpUrl?,
) {
    val visibility = LocalFocusVisibility.current
    var focusNewHeader by remember { mutableStateOf(false) }
    val newHeaderFocus = remember { FocusRequester() }
    var focusAddHeader by remember { mutableStateOf(false) }
    val addHeaderFocus = remember { FocusRequester() }
    FormGroup(AdvancedGroup.SpecialSetups.title, place = { places.special = it }) {
        rows.forEach { row ->
            when (row) {
                AdvancedRow.Headers -> {
                    FormRow(SignInWords.CUSTOM_HEADERS, SignInWords.HEADERS_DESCRIPTION)
                    form.headers.forEachIndexed { index, header ->
                        key(form, form.headerIds[index]) {
                            val id = form.headerIds[index]
                            HeaderRow(
                                header,
                                onName = { form.setHeaderName(id, it) },
                                onValue = { form.setHeaderValue(id, it) },
                                onRemove = { form.removeHeader(id); if (visibility.keyboard) focusAddHeader = true },
                                submit = submit,
                                nameFocus = if (index == form.headers.lastIndex) newHeaderFocus else null,
                            )
                        }
                    }
                    Box(Modifier.fillMaxWidth().padding(horizontal = RowInset, vertical = Space.M)) {
                        GlazeCapsule(null, SignInWords.ADD_HEADER, { form.addHeader(); focusNewHeader = true }, Modifier.focusRequester(addHeaderFocus), height = ControlHeight.M)
                    }
                }
                AdvancedRow.Certificate -> CertificateRow(app, form, replacingId, url, home)
                else -> Unit
            }
        }
    }
    LaunchedEffect(focusNewHeader, form.headers.size) {
        if (focusNewHeader) {
            // The rows are drawn in the card's own pass, after this runs: the
            // new row holds the requester from the next frame.
            withFrameNanos { }
            runCatching { newHeaderFocus.requestFocus() }
            focusNewHeader = false
        }
    }
    LaunchedEffect(focusAddHeader, form.headers.size) {
        if (focusAddHeader) {
            runCatching { addHeaderFocus.requestFocus() }
            focusAddHeader = false
        }
    }
}

// The words of the last link refused here, under the result line.
@Composable
internal fun LinkNote(form: SignInForm) {
    form.linkNote?.let { FormNote(it) }
}

// Asks before trusting a certificate the system does not, in the phone's
// words. It shows the host and the certificate's fingerprint, so the
// listener can compare it with the server's own. Nothing is trusted unless
// they say so.
@Composable
internal fun TrustQuestion(question: CertificateQuestion, onTrust: () -> Unit, onCancel: () -> Unit, changed: Boolean = false) {
    PopupPadding {
        // The question as a sheet's title, then what it means close under it.
        Column(Modifier.fillMaxWidth().padding(top = Space.S), verticalArrangement = Arrangement.spacedBy(Space.M)) {
            Txt(
                if (changed) SignInWords.TRUST_CHANGED_TITLE else SignInWords.TRUST_TITLE,
                SheetTitleWords,
                OctoColors.TextPrimary,
                Modifier.semantics { heading() },
                maxLines = 2,
            )
            Txt(
                if (changed) SignInWords.TRUST_CHANGED_DETAIL else SignInWords.trustDetail("computer"),
                OctoType.bodySmall,
                OctoColors.TextSecondary,
                maxLines = 8,
            )
        }
        Column {
            Txt(SignInWords.TRUST_HOST, OctoType.caption, OctoColors.TextMuted)
            Txt(question.host, OctoType.bodySmall)
        }
        Column {
            Txt(SignInWords.TRUST_FINGERPRINT, OctoType.caption, OctoColors.TextMuted)
            // Two lines of sixteen pairs, so no pair is split.
            val pairs = formatFingerprint(question.fingerprint).split(':')
            Txt(pairs.chunked(16).joinToString("\n") { it.joinToString(":") }, OctoType.caption.copy(fontFamily = FontFamily.Monospace), maxLines = 3)
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            GlazeCapsule(null, "Cancel", onCancel, height = ControlHeight.L)
            AccentButton(SignInWords.TRUST_CONFIRM, onTrust, Modifier.widthIn(min = SheetMainButton), size = ButtonSize.Medium)
        }
    }
}

// Asks before a server that answers only over plain http is signed in to.
@Composable
internal fun PlainQuestion(ask: PlainAsk, onUse: () -> Unit, onCancel: () -> Unit) {
    PopupPadding {
        Column(Modifier.fillMaxWidth().padding(top = Space.S), verticalArrangement = Arrangement.spacedBy(Space.M)) {
            Txt(SignInWords.PLAIN_TITLE, SheetTitleWords, OctoColors.TextPrimary, Modifier.semantics { heading() }, maxLines = 3)
            Txt(ask.detail, OctoType.bodySmall, OctoColors.TextSecondary, maxLines = 12)
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            GlazeCapsule(null, "Cancel", onCancel, height = ControlHeight.L)
            AccentButton(SignInWords.PLAIN_CONFIRM, onUse, Modifier.widthIn(min = SheetMainButton), size = ButtonSize.Medium)
        }
    }
}

// A host of the server in use showing another certificate than the one
// the listener trusted there, asked about again in the middle of the
// window. Trusting it keeps its pin, so the next request (and the audio
// engine's next connection) goes through. Closing it any way but trusting
// counts as no, and that certificate is not asked about again.
fun askAboutChangedCertificate(popups: PopupHost, security: ServerSecurity, question: CertificateQuestion) {
    popups.showCentred(width = 420.dp, scrim = true) { close ->
        val trusted = remember { booleanArrayOf(false) }
        DisposableEffect(Unit) { onDispose { if (!trusted[0]) security.answered(question, trusted = false) } }
        TrustQuestion(
            question,
            onTrust = {
                trusted[0] = true
                security.trust(question.host, question.pin)
                security.answered(question, trusted = true)
                close()
            },
            onCancel = close,
            changed = true,
        )
    }
}
