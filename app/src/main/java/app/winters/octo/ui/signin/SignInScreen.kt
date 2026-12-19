package app.winters.octo.ui.signin

import android.security.KeyChain
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.overscroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.withoutEventHandling
import androidx.compose.foundation.withoutVisualEffect
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.AutoClearFocusBehavior
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import app.winters.octo.R
import app.winters.octo.connection.AdvancedGroup
import app.winters.octo.connection.AdvancedRow
import app.winters.octo.connection.GatewayWords
import app.winters.octo.connection.PlainAsk
import app.winters.octo.connection.SignInVisit
import app.winters.octo.connection.SignInWords
import app.winters.octo.connection.advancedLayout
import app.winters.octo.connection.formatFingerprint
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlassPopup
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.HorizonColumn
import app.winters.octo.design.HorizonMeasures
import app.winters.octo.design.HorizonPlan
import app.winters.octo.design.HorizonScene
import app.winters.octo.design.HorizonState
import app.winters.octo.design.HorizonTitle
import app.winters.octo.design.JoinedDivider
import app.winters.octo.design.JoinedPanel
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.SchemeWord
import app.winters.octo.design.WideButton
import app.winters.octo.design.saidAfter
import app.winters.octo.subsonic.AuthMode
import app.winters.octo.subsonic.FamilyLink
import app.winters.octo.subsonic.Scheme
import app.winters.octo.subsonic.gateway.GatewayKind
import app.winters.octo.ui.common.BackButton
import app.winters.octo.ui.common.CalloutEffect
import app.winters.octo.ui.common.CalloutFocus
import app.winters.octo.ui.common.CalloutHost
import app.winters.octo.ui.common.Choice
import app.winters.octo.ui.common.ChoiceRequest
import app.winters.octo.ui.common.DetailTopGap
import app.winters.octo.ui.common.FormCertificateRow
import app.winters.octo.ui.common.FormChoiceRow
import app.winters.octo.ui.common.FormDivider
import app.winters.octo.ui.common.FormError
import app.winters.octo.ui.common.FormFieldRow
import app.winters.octo.ui.common.FormGroupCard
import app.winters.octo.ui.common.FormGroupTitle
import app.winters.octo.ui.common.FormNote
import app.winters.octo.ui.common.FormRowTitle
import app.winters.octo.ui.common.FormSectionHead
import app.winters.octo.ui.common.HeaderRow
import app.winters.octo.ui.common.JoinedField
import app.winters.octo.ui.common.JoinedNote
import app.winters.octo.ui.common.JoinedNoteGap
import app.winters.octo.ui.common.JoinedStatus
import app.winters.octo.ui.common.LocalCalloutHost
import app.winters.octo.ui.common.LocalChoiceSheet
import app.winters.octo.ui.common.LocalFeedback
import app.winters.octo.ui.common.LocalHaze
import app.winters.octo.ui.common.LocalReduceMotion
import app.winters.octo.ui.common.PopupQuestion
import app.winters.octo.ui.common.glideTo
import app.winters.octo.ui.common.octoIcon
import app.winters.octo.ui.common.rememberLast
import app.winters.octo.ui.family.LocalQrScanner
import app.winters.octo.ui.family.passwordStrength
import app.winters.octo.ui.family.shownServer
import app.winters.octo.ui.nav.ServerForm
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import kotlin.math.roundToInt

// Soft edges on the page's scroll. What runs up under the back button melts
// away over the top gap instead of showing through behind it; what runs on
// past the bottom fades out over BottomFade, gently at both ends. Each shows
// only while there is more of the page that way, coming in over the first
// stretch scrolled so it never pops.
private fun Modifier.pageFades(scroll: ScrollState): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val top = DetailTopGap.toPx()
        val above = (scroll.value / top).coerceIn(0f, 1f)
        if (above > 0f) {
            val hidden = Shown.copy(alpha = 1f - above)
            drawRect(
                Brush.verticalGradient(0f to hidden, 0.4f to hidden, 1f to Shown, endY = top),
                size = Size(size.width, top),
                blendMode = BlendMode.DstIn,
            )
        }
        val bottom = BottomFade.toPx()
        val below = ((scroll.maxValue - scroll.value) / bottom).coerceIn(0f, 1f)
        if (below > 0f) {
            drawRect(
                Brush.verticalGradient(*easedStops(1f, 1f - below), startY = size.height - bottom, endY = size.height),
                topLeft = Offset(0f, size.height - bottom),
                size = Size(size.width, bottom),
                blendMode = BlendMode.DstIn,
            )
        }
    }

// How tall the soft edge at the bottom of the page's scroll is.
private val BottomFade = 24.dp

// How much of Advanced's first card shows under its group's title, above the
// soft bottom edge, once Advanced is opened from its head.
private val AdvancedPeek = 24.dp

// Whether Advanced's head opened it: only that opening scrolls its first
// group into view. Not state: the effect that scrolls reads and clears it.
private class HeadOpening {
    var fromHead = false
}

// What a fade's mask draws where the page shows: only its alpha counts.
private val Shown = Color.Black

// The stops of a fade's mask from showing `from` to showing `to`, along a
// smooth step, so it starts and ends gently.
private fun easedStops(from: Float, to: Float): Array<Pair<Float, Color>> = Array(9) { i ->
    val t = i / 8f
    t to Shown.copy(alpha = from + (to - from) * t * t * (3 - 2 * t))
}

// Opened from Settings. Signing in goes back there, and the server's
// music starts copying on its own. When editing, it starts from the saved
// connection and signs in again with the changes.
//
// From the list of servers it is the sheet for adding a server (the one in
// use stays), editing a kept one, or signing in to one again.
//
// The camera opens over the page as a modal: focus stays in it, the page
// behind it is out of a screen reader's reach, Back closes it, and every way
// it closes gives focus a home out of touch mode (where Android cannot
// leave nothing focused): Cancel, Back and Escape return to the button that
// opened it, and a link it read goes to the address.
@Composable
fun SignInScreen(
    onBack: () -> Unit,
    // Called once it has signed in: the page closes itself (its own entry,
    // never whatever was pushed over it while it ran).
    onDone: () -> Unit,
    editing: Boolean = false,
    form: ServerForm? = null,
    serverId: String? = null,
    note: String? = null,
    // Opened from a family link: an invite, a sign-in from another device,
    // or a server and username to fill in. `joinOpened` tells this opening
    // from a page drawn again.
    join: FamilyLink? = null,
    joinOpened: Long = 0,
    said: String? = null,
    vm: SignInViewModel = hiltViewModel(),
) {
    val feedback = LocalFeedback.current
    val focusManager = LocalFocusManager.current
    val inputModes = LocalInputModeManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scanCancel = remember { FocusRequester() }
    val scanAgain = remember { FocusRequester() }
    val addressFocus = remember { FocusRequester() }
    val closeScanner = { if (inputModes.inputMode != InputMode.Touch) scanAgain.requestFocus(); vm.scanning = false }
    val focusAddress = { if (inputModes.inputMode != InputMode.Touch) addressFocus.requestFocus() }
    val onFound: (FamilyLink) -> Unit = { if (vm.scanning) { focusAddress(); vm.startJoin(it) } }
    LaunchedEffect(join, joinOpened) { if (join != null) vm.open(join, joinOpened) { focusAddress() } }
    LaunchedEffect(editing) { if (editing) vm.startEditing() }
    LaunchedEffect(form) { if (form != null) vm.start(form, serverId, note, said) }
    LaunchedEffect(vm.signedIn) {
        if (vm.signedIn) {
            vm.notice?.let(feedback::done)
            onDone()
        }
    }
    // The camera opening: in touch mode nothing stays focused; otherwise its
    // Cancel takes focus and the on-screen keyboard closes.
    LaunchedEffect(vm.scanning) { if (vm.scanning) { if (inputModes.inputMode == InputMode.Touch) focusManager.clearFocus() else { scanCancel.requestFocus(); keyboard?.hide() } } }

    // Back while a step commits (a sign-up, a sign-in) does nothing until it
    // ends. With a finished sign-up held it leaves the link and stays, the
    // new username in its field, so the next Back leaves. Otherwise it leaves
    // the link (cancelling a hand-over that waits for the other device) and
    // the page.
    val back = {
        when {
            vm.committing -> Unit
            vm.holdsSignUp -> vm.stopJoin()
            else -> {
                vm.stopJoin()
                onBack()
            }
        }
    }
    Box(Modifier.fillMaxSize().background(OctoColors.Background)) {
        Box(Modifier.fillMaxSize().then(if (vm.scanning) Modifier.clearAndSetSemantics {} else Modifier)) {
            SignInForm(vm, scanAgain, addressFocus)
            BackButton(back, enabled = !vm.committing)
        }
        // The camera, over everything, until it reads a family link.
        if (vm.scanning) LocalQrScanner.current(onFound, closeScanner, scanCancel)
    }
    BackHandler(enabled = vm.busy || vm.holdsSignUp) { back() }
    // While the camera is open, Back and Escape close it (the handler
    // composed last wins).
    BackHandler(enabled = vm.scanning) { closeScanner() }
    TrustSheet(vm.question?.let { TrustAsk(it.host, it.fingerprint) }, onTrust = vm::trust, onCancel = vm::distrust)
    PlainSheet(vm.plainAsk, onUse = vm::usePlain, onCancel = vm::refusePlain)
}

// The sign-in page: Octo's octopus on a planet's lit edge (HorizonScene),
// and on the planet the title and its line, the fields joined in one panel
// (the address and the sign-in, or a family link's own rows), its notes, the
// button with what the last attempt came to under it, and Advanced. The
// scene lies behind the scroll, under the status bar too, and moves with it.
// The light comes in with the octopus, which rises a little; the words and
// the fields follow a beat apart. With the phone's animations off everything
// only fades in.
//
// With the on-screen keyboard up, the field that holds focus and the button
// under the fields are brought into view together, where both fit.
//
// A failure that met a sign-in page, and picking API key with no key kept,
// each bring their part into view (CalloutEffect, here at the page's level
// so closing Advanced never ends it).
@Composable
private fun SignInForm(vm: SignInViewModel, scanAgain: FocusRequester, addressFocus: FocusRequester) {
    val still = LocalReduceMotion.current
    val mark = remember { Animatable(0f) }
    val words = remember { Animatable(0f) }
    val card = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        val spec = if (still) CalmFade else Rise
        launch { mark.animateTo(1f, spec) }
        launch {
            if (!still) delay(WORDS_AFTER_MS)
            words.animateTo(1f, spec)
        }
        launch {
            if (!still) delay(CARD_AFTER_MS)
            card.animateTo(1f, spec)
        }
    }
    val density = LocalDensity.current
    val rise = with(density) { 14.dp.toPx() }
    val scroll = rememberScrollState()
    val ime = WindowInsets.ime
    val calloutFocus = remember { CalloutFocus() }
    var content by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var gatewayGroup by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var gatewayTitle by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var keyRow by remember { mutableStateOf<LayoutCoordinates?>(null) }
    // Read in this part's own body, which a side effect's reads are not, so
    // the groups fade in or out on every change of it, a tap on the head
    // included.
    val advancedOpen = vm.advancedOpen
    val advanced = remember { MutableTransitionState(advancedOpen) }
    SideEffect { advanced.targetState = advancedOpen }
    val topInset = with(density) { (DetailTopGap + 12.dp).roundToPx() }
    val host = content?.let {
        CalloutHost(
            scroll = scroll,
            topInset = topInset,
            content = it,
            settled = { advanced.isIdle && advanced.currentState },
            imeBottom = { ime.getBottom(density) },
            focus = calloutFocus,
            fade = with(density) { BottomFade.roundToPx() },
        )
    }
    CalloutEffect(vm.calloutPending, host, { gatewayGroup }, vm::calloutShown)
    CalloutEffect(vm.keyPending, host?.copy(settled = { true }), { keyRow }, vm::keyShown)

    // Advanced opened from its head (a tap, or the keyboard's Enter) brings
    // its first group's title, with the top of that group's card, above the
    // soft bottom edge in one glide, or at once with calm motion, so groups
    // that open under a head low on the screen are seen. A page that already
    // shows that much stays where it is, and a callout on its way does its
    // own scroll instead.
    val opening = remember { HeadOpening() }
    val reveal = with(density) { (AdvancedPeek + BottomFade).roundToPx() }
    LaunchedEffect(advancedOpen) {
        if (!advancedOpen || !opening.fromHead) return@LaunchedEffect
        opening.fromHead = false
        if (vm.calloutPending || vm.keyPending) return@LaunchedEffect
        val title = snapshotFlow { gatewayTitle?.takeIf { it.isAttached } }.filterNotNull().first()
        val page = content?.takeIf { it.isAttached } ?: return@LaunchedEffect
        val target = page.localPositionOf(title, Offset.Zero).y.roundToInt() + title.size.height + reveal - scroll.viewportSize
        if (target <= scroll.value) return@LaunchedEffect
        if (still) scroll.scrollTo(target) else scroll.glideTo(target)
    }

    var button by remember { mutableStateOf<LayoutCoordinates?>(null) }
    LaunchedEffect(Unit) {
        snapshotFlow { calloutFocus.row?.takeIf { ime.getBottom(density) > 0 } to scroll.viewportSize }.collectLatest { (row, view) ->
            if (row == null || vm.calloutPending || vm.keyPending) return@collectLatest
            delay(KEYBOARD_RESTS_MS)
            val page = content?.takeIf { it.isAttached } ?: return@collectLatest
            val sends = button?.takeIf { it.isAttached } ?: return@collectLatest
            if (!row.isAttached) return@collectLatest
            val foot = page.localPositionOf(sends, Offset.Zero).y.roundToInt() + sends.size.height + with(density) { BottomFade.roundToPx() }
            val top = page.localPositionOf(row, Offset.Zero).y.roundToInt() - with(density) { DetailTopGap.roundToPx() }
            val target = minOf(foot - view, top)
            if (target <= scroll.value) return@collectLatest
            if (still) scroll.scrollTo(target) else scroll.glideTo(target)
        }
    }

    val (title, lines) = headOf(vm)
    val scene = remember { HorizonState() }
    val light = rememberHazeState()
    val pull = rememberOverscrollEffect()
    val bars = WindowInsets.systemBars
    val direction = LocalLayoutDirection.current
    val top = bars.getTop(density)
    CompositionLocalProvider(LocalCalloutHost provides host) {
        BoxWithConstraints(Modifier.fillMaxSize().overscroll(pull?.withoutEventHandling())) {
            val plan = HorizonPlan(maxWidth, maxHeight)
            val left = with(density) { bars.getLeft(density, direction).toDp() }
            val right = with(density) { bars.getRight(density, direction).toDp() }
            val measures = remember(title, plan, density.fontScale) { HorizonMeasures() }
            HorizonScene(
                scene,
                plan,
                rememberOctopus(),
                octopusName = "Octo",
                haze = light,
                scrolled = { scroll.value },
                mark = { mark.value },
                busy = vm.busy,
                middle = (maxWidth + left - right) / 2,
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .imePadding()
                    .pageFades(scroll)
                    .verticalScroll(scroll, overscrollEffect = pull?.withoutVisualEffect()),
            ) {
                HorizonColumn(
                    scene,
                    plan,
                    measures,
                    from = top,
                    end = with(density) { 32.dp.roundToPx() },
                    modifier = Modifier.fillMaxWidth().onGloballyPositioned { content = it },
                    head = { HorizonTitle(title, lines, plan, Modifier.entrance(words, rise, still)) },
                    form = {
                        Column(Modifier.fillMaxWidth().padding(top = PanelGap).entrance(card, rise, still), horizontalAlignment = Alignment.CenterHorizontally) {
                            MainCard(vm, light, addressFocus) { keyRow = it }
                            MainNotes(vm)
                            if (vm.joining) JoinButtons(vm, scanAgain, measures) { button = it } else SignInButtons(vm, measures) { button = it }
                            // Advanced shows for a family link too: a server
                            // behind a sign-in page needs its fields before
                            // the link can go.
                            FormSectionHead(
                                SignInWords.ADVANCED,
                                SignInWords.ADVANCED_LINE,
                                vm.advancedOpen,
                                {
                                    vm.advancedOpen = !vm.advancedOpen
                                    opening.fromHead = vm.advancedOpen
                                },
                                Modifier.padding(top = 20.dp),
                            )
                        }
                    },
                    groups = {
                        AnimatedVisibility(advanced, enter = fadeIn(), exit = fadeOut()) {
                            Advanced(vm, onGatewayTitle = { gatewayTitle = it }) { gatewayGroup = it }
                        }
                    },
                )
            }
        }
    }
}

// The room between the title's line and the panel.
private val PanelGap = 28.dp

// How long the on-screen keyboard has to have stood still before the button
// is brought up over it.
private const val KEYBOARD_RESTS_MS = 120L

// The page's title and the lines under it. A page opened from the list of
// servers says what its form is for; otherwise a family link says what it
// does, and a sign-in greets the person, naming the server when one was
// filled in for them.
internal fun headOf(vm: SignInViewModel): Pair<String, List<String>> {
    val heading = vm.heading
    return when {
        heading != null && vm.form == ServerForm.SignIn -> SignInWords.title(SignInVisit.Known) to listOfNotNull(heading, vm.subheading)
        heading != null -> heading to listOfNotNull(vm.subheading)
        vm.invite != null -> SignInWords.title(SignInVisit.Invite) to listOf(OctoStrings.t("signin.page.invite_sub"))
        vm.handOver != null -> SignInWords.title(SignInVisit.HandOver) to listOf(OctoStrings.t("signin.page.handover_sub"))
        vm.joining -> SignInWords.title(SignInVisit.Scan) to listOf(OctoStrings.t("signin.page.scan_sub"))
        vm.editing -> SignInWords.title(SignInVisit.Connection) to listOf(OctoStrings.t("signin.page.connection_sub"))
        else -> vm.filledHost?.let { SignInWords.title(SignInVisit.Known) to listOf(SignInWords.musicAt(it)) }
            ?: (SignInWords.title(SignInVisit.New) to listOf(OctoStrings.t("signin.page.new_sub")))
    }
}

// The joined panel: the address (with its scheme at the start), the server's
// name when adding or editing one, then the sign-in: a username with the
// password or the API key, or, for a family link, an invite's name and
// password or a hand-over's status. The keyboard's Next only ever goes to a
// field drawn after it; a field with none after it says Done.
@Composable
private fun MainCard(vm: SignInViewModel, light: HazeState, addressFocus: FocusRequester, onKeyRow: (LayoutCoordinates) -> Unit) {
    val showsName = vm.form == ServerForm.Add || vm.form == ServerForm.Edit
    JoinedPanel(light) {
        JoinedField(
            icon = OctoIcons.Globe,
            title = SignInWords.SERVER_ADDRESS,
            value = vm.address,
            onChange = { if (!vm.takeJoinLink(it)) vm.typeAddressFromField(it) },
            placeholder = "music.example.com",
            keyboardType = KeyboardType.Uri,
            imeAction = if (vm.joining && vm.invite == null && !showsName) ImeAction.Done else ImeAction.Next,
            after = { SchemeButton(vm.address, vm.scheme, enabled = !vm.holdsSignUp, onClick = vm::toggleScheme) },
            focus = addressFocus,
            readOnly = vm.holdsSignUp,
        )
        LinkNote(vm)
        if (showsName) {
            JoinedDivider()
            JoinedField(
                icon = OctoIcons.Rename,
                title = SignInWords.SERVER_NAME,
                optional = true,
                value = vm.label,
                onChange = { vm.label = it },
                placeholder = SignInWords.NAME_PLACEHOLDER,
                capitalization = KeyboardCapitalization.Words,
                autocorrect = true,
                imeAction = if (vm.joining && vm.invite == null) ImeAction.Done else ImeAction.Next,
            )
        }
        val handOver = vm.handOver
        when {
            handOver != null -> {
                JoinedDivider()
                val host = shownServer(handOver.server)
                JoinedStatus(vm.handOverStep ?: if (vm.error != null) OctoStrings.t("signin.page.not_signed_in_yet", "host" to host) else OctoStrings.t("signin.page.ready_to_sign_in", "host" to host), OctoIcons.Phone, vm.busy)
            }
            vm.invite != null -> {
                JoinedDivider()
                JoinedField(
                    icon = OctoIcons.Account,
                    title = SignInWords.YOUR_NAME,
                    value = vm.inviteName,
                    onChange = { vm.inviteName = it },
                    placeholder = SignInWords.REQUIRED,
                    contentType = ContentType.PersonFullName,
                    capitalization = KeyboardCapitalization.Words,
                    autocorrect = true,
                    imeAction = ImeAction.Next,
                )
                JoinedDivider()
                JoinedField(
                    icon = OctoIcons.Lock,
                    title = SignInWords.PASSWORD,
                    detail = passwordStrength(vm.invitePassword),
                    value = vm.invitePassword,
                    onChange = { vm.invitePassword = it },
                    placeholder = SignInWords.REQUIRED,
                    secret = true,
                    contentType = ContentType.NewPassword,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Next,
                )
                JoinedDivider()
                JoinedField(
                    icon = OctoIcons.Lock,
                    title = SignInWords.PASSWORD_AGAIN,
                    value = vm.inviteAgain,
                    onChange = { vm.inviteAgain = it },
                    placeholder = SignInWords.REQUIRED,
                    secret = true,
                    contentType = ContentType.NewPassword,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                    onSubmit = vm::join,
                )
            }
            vm.joining -> Unit
            else -> {
                JoinedDivider()
                JoinedField(
                    icon = OctoIcons.Account,
                    title = SignInWords.USERNAME,
                    optional = vm.useApiKey,
                    value = vm.username,
                    onChange = { vm.username = it },
                    placeholder = if (vm.useApiKey) "" else SignInWords.REQUIRED,
                    contentType = ContentType.Username,
                    imeAction = ImeAction.Next,
                )
                JoinedDivider()
                if (vm.useApiKey) {
                    JoinedField(
                        icon = OctoIcons.Key,
                        title = SignInWords.API_KEY,
                        value = vm.apiKey,
                        onChange = { vm.apiKey = it },
                        placeholder = if (vm.keepsKey) SignInWords.UNCHANGED else SignInWords.REQUIRED,
                        secret = true,
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                        onSubmit = vm::submit,
                        modifier = Modifier.onGloballyPositioned(onKeyRow),
                    )
                } else {
                    JoinedField(
                        icon = OctoIcons.Lock,
                        title = SignInWords.PASSWORD,
                        value = vm.password,
                        onChange = { vm.password = it },
                        placeholder = if (vm.keepsPassword) SignInWords.UNCHANGED else SignInWords.REQUIRED,
                        secret = true,
                        contentType = ContentType.Password,
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                        onSubmit = vm::submit,
                    )
                }
            }
        }
    }
}

// A family link refused here, said under the address it was pasted into,
// which stays above the keyboard while it has focus; it is brought into
// view as it appears.
@Composable
private fun LinkNote(vm: SignInViewModel) {
    val words = vm.linkNote ?: return
    val seen = remember { BringIntoViewRequester() }
    LaunchedEffect(words) { seen.bringIntoView() }
    FormNote(words, Modifier.bringIntoViewRequester(seen).then(JoinedNote).padding(bottom = 12.dp), gap = JoinedNoteGap)
}

// The notes under the main card: how the connection travels, then what a
// family link asks of the person.
@Composable
private fun MainNotes(vm: SignInViewModel) {
    vm.said?.let { FormNote(it, JoinedNote, gap = JoinedNoteGap) }
    ConnectionNote(vm)
    val invite = vm.invite
    when {
        vm.handOver != null -> FormNote(OctoStrings.t("signin.page.handover_note"), JoinedNote, gap = JoinedNoteGap)
        invite != null -> FormNote(OctoStrings.t("signin.page.invite_note", "server" to shownServer(invite.server)), JoinedNote, gap = JoinedNoteGap)
        vm.joining -> FormNote(OctoStrings.t("signin.page.join_note"), JoinedNote, gap = JoinedNoteGap)
    }
}

// Sign in (or Add, or Save), what the last attempt came to, and the
// scanner for a family QR code. `onButton` hears where the main button is.
@Composable
private fun SignInButtons(vm: SignInViewModel, measures: HorizonMeasures, onButton: (LayoutCoordinates) -> Unit) {
    WideButton(
        text = when (vm.form) {
            ServerForm.Add -> OctoStrings.t("action.add")
            ServerForm.Edit -> OctoStrings.t("action.save")
            ServerForm.SignIn -> OctoStrings.t("server.sign_in")
            null -> if (vm.editing) OctoStrings.t("signin.page.save_reconnect") else OctoStrings.t("server.sign_in")
        },
        onClick = vm::submit,
        loading = vm.busy,
        enabled = vm.ready,
        arrow = octoIcon(OctoIcons.Back),
        modifier = Modifier.padding(top = ButtonGap).onGloballyPositioned(onButton),
    )
    ResultLine(vm, measures)
    if (vm.form == null && !vm.editing) {
        // An invite, or a sign-in shown on another device of one's own, under
        // the button on its right edge; off while a sign-in runs.
        Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.CenterEnd) {
            GlazeButton(
                OctoStrings.t("signin.page.scan_family_code"),
                vm::scanFamilyCode,
                enabled = !vm.busy,
                size = ButtonSize.Small,
                icon = octoIcon(OctoIcons.Camera),
            )
        }
    }
}

// Sign up (or, for a sign-in from another device, Try again), what the last
// attempt came to, the scanner, and the way back to signing in with a
// password.
@Composable
private fun JoinButtons(vm: SignInViewModel, scanAgain: FocusRequester, measures: HorizonMeasures, onButton: (LayoutCoordinates) -> Unit) {
    when {
        vm.invite != null -> WideButton(
            text = OctoStrings.t("signin.page.sign_up"),
            onClick = vm::join,
            loading = vm.busy,
            enabled = vm.joinProblem == null,
            arrow = octoIcon(OctoIcons.Back),
            modifier = Modifier.padding(top = ButtonGap).onGloballyPositioned(onButton),
        )
        vm.handOver != null && !vm.busy -> WideButton(
            text = OctoStrings.t("family.common.try_again"),
            onClick = vm::receive,
            arrow = octoIcon(OctoIcons.Back),
            modifier = Modifier.padding(top = ButtonGap).onGloballyPositioned(onButton),
        )
    }
    ResultLine(vm, measures)
    // The scanner and the way back to a password sign-in, under the button
    // on its right edge, where Scan a family QR code sits on the plain page.
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        if (vm.handOver == null) {
            GlazeButton(
                OctoStrings.t("signin.page.scan_code"),
                { vm.scanning = true },
                size = ButtonSize.Small,
                icon = octoIcon(OctoIcons.Camera),
                modifier = Modifier.padding(top = 12.dp).focusRequester(scanAgain),
            )
        }
        GlazeButton(OctoStrings.t("signin.page.with_password"), vm::stopJoin, enabled = !vm.committing, size = ButtonSize.Small, modifier = Modifier.padding(top = 12.dp))
    }
}

// What the last attempt came to, under its button: while the sign-in page
// group calls the failure out, a pointer that brings the group into view;
// otherwise the failure itself.
@Composable
private fun ResultLine(vm: SignInViewModel, measures: HorizonMeasures) {
    Box(Modifier.saidAfter(measures)) {
        val error = vm.error ?: return@Box
        if (vm.callout && vm.advancedOpen) {
            FormError(GatewayWords.POINTER, JoinedNote, onClick = vm::pointTo, gap = JoinedNoteGap)
        } else {
            FormError(error, JoinedNote, gap = JoinedNoteGap)
        }
    }
}

// The room between the panel (or its last note) and the main button.
private val ButtonGap = 16.dp

// How the octopus and the words come in: a soft spring, or with calm
// motion a quick fade. The words and the fields start this long after it.
private val Rise = spring<Float>(dampingRatio = 0.8f, stiffness = 160f)
private val CalmFade = tween<Float>(durationMillis = 180, easing = LinearOutSlowInEasing)
private const val WORDS_AFTER_MS = 110L
private const val CARD_AFTER_MS = 200L

// Fades something in as `shown` goes from 0 to 1, rising into place by
// `rise` pixels unless motion is calm.
private fun Modifier.entrance(shown: Animatable<Float, *>, rise: Float, still: Boolean): Modifier = graphicsLayer {
    val p = shown.value
    alpha = (p / 0.6f).coerceIn(0f, 1f)
    translationY = if (still) 0f else (1f - p) * rise
}

// Octo's octopus in a box of its own shape, from the opening's picture,
// which keeps a wide margin round it.
@Composable
private fun rememberOctopus(): Painter {
    val picture = octoIcon(R.drawable.splash_octopus)
    return remember(picture) { OctopusPainter(picture) }
}

private class OctopusPainter(private val picture: Painter) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        val unit = size.width / OCTOPUS_WIDE
        translate(-OCTOPUS_LEFT * unit, -OCTOPUS_TOP * unit) {
            with(picture) { draw(Size(PICTURE_SIDE * unit, PICTURE_SIDE * unit)) }
        }
    }
}

// The opening's picture, in its own units: its side, and where in it the
// octopus starts and how wide it is.
private const val PICTURE_SIDE = 288f
private const val OCTOPUS_LEFT = 72.6376f
private const val OCTOPUS_TOP = 78.3519f
private const val OCTOPUS_WIDE = 537f * 0.265782f

// The scheme of a typed address, at its line's end (see SchemeWord). A tap
// switches between https and http; it is picked by itself as the address is
// typed (http at home, https anywhere else), and a sign-in finds the one
// that works. While the address is held (a finished sign-up signs in there)
// it takes no tap.
@Composable
private fun SchemeButton(address: String, scheme: Scheme, enabled: Boolean, onClick: () -> Unit) {
    if (address.isBlank()) return
    val secure = scheme == Scheme.Https
    SchemeWord(
        scheme.word,
        carets = octoIcon(OctoIcons.UpDown),
        changes = enabled,
        press = Modifier
            .clickable(enabled = enabled, interactionSource = null, indication = null, role = Role.Button, onClickLabel = if (secure) OctoStrings.t("signin.page.use_http") else OctoStrings.t("signin.page.use_https"), onClick = onClick)
            .semantics { contentDescription = if (secure) OctoStrings.t("signin.page.is_https") else OctoStrings.t("signin.page.is_http") },
    )
}

// How the connection travels, as a note under the main card with its lock:
// encrypted, plain on the home network, or plain across the internet, said
// plainly. A password or an API key that would itself travel as it is across
// the internet is an error. A family link signs in the normal way.
@Composable
private fun ConnectionNote(vm: SignInViewModel) {
    val url = vm.url ?: return
    val mode = if (vm.joining) AuthMode.Token else vm.mode
    when {
        url.isHttps -> FormNote(OctoStrings.t("signin.page.encrypted"), JoinedNote, icon = OctoIcons.Lock, gap = JoinedNoteGap)
        !vm.insecure -> FormNote(OctoStrings.t("signin.page.plain_home"), JoinedNote, icon = OctoIcons.LockOpen, iconTint = OctoColors.TextMuted, gap = JoinedNoteGap)
        mode == AuthMode.LegacyPassword -> FormError(OctoStrings.t("signin.page.plain_legacy"), JoinedNote, gap = JoinedNoteGap)
        mode == AuthMode.ApiKey -> FormError(SignInWords.API_KEY_IN_THE_OPEN, JoinedNote, gap = JoinedNoteGap)
        else -> FormNote(
            OctoStrings.t("signin.page.plain_scrambled"),
            JoinedNote,
            icon = OctoIcons.LockOpen,
            iconTint = OctoColors.TextSecondary,
            gap = JoinedNoteGap,
        )
    }
}

// The settings most servers never need, in three groups in the order every
// app draws them: getting to the server (a sign-in page in front of it and
// the home address), signing in (the Method; left out for a family link,
// whose way of signing in is the link's), and special setups (custom headers
// and the client certificate). `onGatewayTitle` hears where the first
// group's title sits, down to the top of its card; `onGatewayGroup` where
// the whole group sits, from its title through its last note.
@Composable
internal fun Advanced(vm: SignInViewModel, onGatewayTitle: (LayoutCoordinates) -> Unit = {}, onGatewayGroup: (LayoutCoordinates) -> Unit = {}) {
    val layout = advancedLayout(vm.joining, vm.takesApiKeys, vm.useApiKey, vm.gatewayKind, certificateRow = true)
    Column(Modifier.fillMaxWidth()) {
        layout.groups.forEachIndexed { index, group ->
            key(group.group) {
                val gap = if (index == 0) 12.dp else 26.dp
                when (group.group) {
                    AdvancedGroup.GettingThere -> GatewayGroup(vm, group.rows, Modifier.padding(top = gap).onGloballyPositioned(onGatewayGroup), onGatewayTitle)
                    AdvancedGroup.SigningIn -> MethodGroup(vm, layout.methods, Modifier.padding(top = gap))
                    AdvancedGroup.SpecialSetups -> SetupsGroup(vm, group.rows, Modifier.padding(top = gap))
                }
            }
        }
    }
}

// The sign-in page in front of the server (Authentik, Authelia, a proxy's
// password or Cloudflare Access): which sign-in it takes from apps, its two
// fields once a kind is picked, named for the page met, and the home
// address. Under the card: a failure it calls out (the card outlined, the
// failure in the group's own words), then what to know about it. `onTitle`
// hears where its title sits.
@Composable
private fun GatewayGroup(vm: SignInViewModel, rows: List<AdvancedRow>, modifier: Modifier, onTitle: (LayoutCoordinates) -> Unit) {
    val sheet = LocalChoiceSheet.current
    val error = vm.error
    val calling = vm.callout && vm.advancedOpen && error != null
    val labels = GatewayWords.fieldLabels(vm.gatewayKind, vm.gateway)
    // Values saved for this kind stay while its fields are left empty.
    val saved = vm.gatewayKind == vm.gatewaySaved
    val kinds = GatewayKind.entries
    Column(modifier.fillMaxWidth()) {
        FormGroupTitle(SignInWords.GROUP_GETTING_THERE, Modifier.onGloballyPositioned(onTitle))
        FormGroupCard(outlined = calling) {
            rows.forEachIndexed { index, row ->
                key(row) {
                    if (index > 0) FormDivider()
                    when (row) {
                        AdvancedRow.PageKind -> FormChoiceRow(
                            title = GatewayWords.LABEL_SECTION,
                            value = GatewayWords.kindLabel(vm.gatewayKind),
                            description = GatewayWords.kindHelper(vm.gatewayKind) ?: GatewayWords.LABEL_CAPTION,
                            answers = kinds.map { GatewayWords.kindLabel(it) },
                            onClick = {
                                sheet.show(
                                    ChoiceRequest(
                                        GatewayWords.LABEL_SECTION,
                                        kinds.map { Choice(GatewayWords.kindLabel(it), GatewayWords.kindHelper(it) ?: GatewayWords.LABEL_CAPTION) },
                                        kinds.indexOf(vm.gatewayKind),
                                    ) { vm.pickGateway(kinds[it]) },
                                )
                            },
                        )
                        AdvancedRow.PageFirst -> FormFieldRow(
                            title = labels.first,
                            value = vm.gatewayFirst,
                            onChange = { vm.gatewayFirst = it },
                            placeholder = if (saved) SignInWords.UNCHANGED else SignInWords.REQUIRED,
                            keyboardType = if (vm.gatewayKind == GatewayKind.CloudflareToken) KeyboardType.Ascii else KeyboardType.Text,
                            imeAction = ImeAction.Next,
                        )
                        AdvancedRow.PageSecond -> FormFieldRow(
                            title = labels.second,
                            value = vm.gatewaySecond,
                            onChange = { vm.gatewaySecond = it },
                            placeholder = if (saved) SignInWords.UNCHANGED else SignInWords.REQUIRED,
                            secret = true,
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                            onSubmit = gatewaySubmit(vm),
                        )
                        AdvancedRow.Home -> FormFieldRow(
                            title = SignInWords.HOME_ADDRESS,
                            optional = true,
                            value = vm.home,
                            onChange = { vm.home = it },
                            placeholder = SignInWords.HOME_PLACEHOLDER,
                            keyboardType = KeyboardType.Uri,
                            imeAction = if (vm.headers.isEmpty()) ImeAction.Done else ImeAction.Next,
                        )
                        else -> Unit
                    }
                }
            }
        }
        if (calling && error != null) FormError(GatewayWords.inGroup(error))
        // A sign-in page's password never crosses the internet readable.
        if (vm.gatewayKind != GatewayKind.None && vm.insecure) FormError(GatewayWords.NEEDS_HTTPS)
        // How to get through the one a sign-in met, or, with none met, what
        // the kind picked needs; for a family link, who to ask for an
        // account there.
        val met = vm.gateway
        if (met != null) FormNote(GatewayWords.hint(met)) else GatewayWords.tip(vm.gatewayKind)?.let { FormNote(it) }
        if (vm.joining) FormNote(GatewayWords.JOIN_HINT)
        FormNote(SignInWords.HOME_NOTE)
    }
}

// What Done in the sign-in page's second field does: signs up with an
// invite, receives a hand-over, signs in otherwise; while joining with no
// link to go by, nothing (the keyboard closes).
private fun gatewaySubmit(vm: SignInViewModel): (() -> Unit)? = when {
    vm.invite != null -> vm::join
    vm.handOver != null -> vm::receive
    vm.joining -> null
    else -> vm::submit
}

// How to sign in: the normal way, the legacy password, or an API key, each
// with its line in the choice.
@Composable
private fun MethodGroup(vm: SignInViewModel, methods: List<AuthMode>, modifier: Modifier) {
    val sheet = LocalChoiceSheet.current
    Column(modifier.fillMaxWidth()) {
        FormGroupTitle(SignInWords.GROUP_SIGNING_IN)
        FormGroupCard {
            FormChoiceRow(
                title = SignInWords.METHOD,
                value = SignInWords.methodLabel(vm.mode),
                description = SignInWords.methodHelper(vm.mode, vm.takesApiKeys),
                answers = methods.map { SignInWords.methodLabel(it) },
                onClick = {
                    sheet.show(
                        ChoiceRequest(
                            SignInWords.METHOD,
                            methods.map { Choice(SignInWords.methodLabel(it), SignInWords.methodHelper(it, vm.takesApiKeys)) },
                            methods.indexOf(vm.mode),
                        ) { vm.pickMethod(methods[it]) },
                    )
                },
            )
        }
    }
}

// Custom headers and the client certificate.
@Composable
private fun SetupsGroup(vm: SignInViewModel, rows: List<AdvancedRow>, modifier: Modifier) {
    Column(modifier.fillMaxWidth()) {
        FormGroupTitle(SignInWords.GROUP_SPECIAL_SETUPS)
        FormGroupCard {
            if (AdvancedRow.Headers in rows) CustomHeaders(vm)
            if (AdvancedRow.Certificate in rows) {
                FormDivider()
                ClientCertificate(vm)
            }
        }
    }
}

// The custom header rows, drawn by their ids, so a Remove takes its own row
// with its focus and its Show. Add header puts focus in the new row's name
// once that row is on screen. A tap on Remove clears focus; out of touch
// mode (where Android cannot leave nothing focused) a Remove of the row that
// holds focus hands it to Add header first, and one elsewhere leaves focus
// where it is. While the rows are drawn a mouse press moves no focus by
// itself: Compose would clear focus on a press outside the focused field,
// before the click runs, and Android would then hand it to the page's first
// control.
@Composable
private fun CustomHeaders(vm: SignInViewModel) {
    val focusManager = LocalFocusManager.current
    val inputModes = LocalInputModeManager.current
    val host = LocalView.current.parent as? AbstractComposeView
    DisposableEffect(host) {
        val before = host?.autoClearFocusBehavior
        host?.autoClearFocusBehavior = AutoClearFocusBehavior.None
        onDispose { if (host != null && before != null) host.autoClearFocusBehavior = before }
    }
    var focusNewHeader by remember { mutableStateOf(false) }
    val newHeaderFocus = remember { FocusRequester() }
    val addHeaderFocus = remember { FocusRequester() }
    var focusedRowId by remember { mutableStateOf<Long?>(null) }
    val headerIds = vm.headerIds
    Column(Modifier.fillMaxWidth()) {
        FormRowTitle(SignInWords.CUSTOM_HEADERS, SignInWords.HEADERS_DESCRIPTION)
        vm.headers.forEachIndexed { index, header ->
            key(headerIds[index]) {
                val id = headerIds[index]
                HeaderRow(
                    name = header.name,
                    value = header.value,
                    saved = header.saved,
                    onName = { vm.setHeaderName(id, it) },
                    onValue = { vm.setHeaderValue(id, it) },
                    onRemove = { if (inputModes.inputMode == InputMode.Touch) focusManager.clearFocus() else if (focusedRowId == id) addHeaderFocus.requestFocus(); vm.removeHeader(id) },
                    modifier = Modifier.onFocusChanged { if (it.hasFocus) focusedRowId = id else if (focusedRowId == id) focusedRowId = null },
                    nameFocus = if (index == vm.headers.lastIndex) newHeaderFocus else null,
                    valueImeAction = if (index == vm.headers.lastIndex) ImeAction.Done else ImeAction.Next,
                )
            }
        }
        GlazeButton(
            SignInWords.ADD_HEADER,
            onClick = {
                vm.addHeader()
                focusNewHeader = true
            },
            size = ButtonSize.Small,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 14.dp).focusRequester(addHeaderFocus),
        )
        LaunchedEffect(focusNewHeader, vm.headers.size) {
            if (focusNewHeader) {
                newHeaderFocus.requestFocus()
                focusNewHeader = false
            }
        }
    }
}

// Picks a certificate installed on the phone, through the phone's own
// picker. Octo only gets to use the one picked. Its expiry date is read
// from the phone's store off the main thread.
@Composable
private fun ClientCertificate(vm: SignInViewModel) {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val alias = vm.clientCert
    val expires by produceState<String?>(null, alias) {
        value = alias?.let { name ->
            withContext(Dispatchers.IO) { runCatching { KeyChain.getCertificateChain(context, name)?.firstOrNull()?.notAfter }.getOrNull() }
        }?.let(::dateWords)
    }
    val until = expires
    FormCertificateRow(
        title = SignInWords.CERT_TITLE,
        line = when {
            alias == null -> SignInWords.CERT_NONE
            until != null -> SignInWords.certificateLine(alias, until)
            else -> alias
        },
        action = if (alias == null) SignInWords.CERT_CHOOSE else SignInWords.CERT_CHANGE,
        onAction = {
            val host = activity
            if (host != null) {
                val url = vm.url
                KeyChain.choosePrivateKeyAlias(
                    host,
                    { picked -> if (picked != null) host.runOnUiThread { vm.clientCert = picked } },
                    null,
                    null,
                    url?.host,
                    url?.port ?: -1,
                    vm.clientCert,
                )
            }
        },
        actionEnabled = activity != null,
        removeName = SignInWords.CERT_REMOVE,
        onRemove = if (alias != null) ({ vm.clientCert = null }) else null,
    )
}

// A date in the phone's own way of writing one.
private fun dateWords(date: Date): String =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(date.toInstant().atZone(ZoneId.systemDefault()))

// Asks before a server that answers only over plain http is signed in to, or
// sent plays. Like the certificate question, a tap outside leaves it waiting.
@Composable
internal fun PlainSheet(ask: PlainAsk?, onUse: () -> Unit, onCancel: () -> Unit) = GlassPopup(
    visible = ask != null,
    anchor = null,
    onDismiss = {},
    backdrop = LocalHaze.current,
    title = SignInWords.PLAIN_TITLE,
    maxWidth = 380.dp,
    onBack = {
        onCancel()
        true
    },
) {
    val shown = rememberLast(ask) ?: return@GlassPopup
    PopupQuestion(
        SignInWords.PLAIN_TITLE,
        shown.detail,
        SignInWords.PLAIN_CONFIRM,
        onConfirm = onUse,
        onCancel = onCancel,
        modifier = Modifier.verticalScroll(rememberScrollState()),
        width = 380.dp,
    )
}

// A certificate to ask about: the host that showed it and its fingerprint.
internal data class TrustAsk(val host: String, val fingerprint: String)

// Asks before trusting a certificate the phone does not. It shows the
// host and the certificate's fingerprint, so the user can compare it with
// the server's own. Nothing is trusted unless they say so. It floats in
// the middle of the screen, above the bar. A tap outside its card leaves
// the question waiting; Back and its own buttons answer it. `changed` asks
// about a host the user trusted another certificate for, met while in use.
@Composable
internal fun TrustSheet(question: TrustAsk?, onTrust: () -> Unit, onCancel: () -> Unit, changed: Boolean = false) {
    val title = if (changed) SignInWords.TRUST_CHANGED_TITLE else SignInWords.TRUST_TITLE
    GlassPopup(
        visible = question != null,
        anchor = null,
        onDismiss = {},
        backdrop = LocalHaze.current,
        title = title,
        maxWidth = 380.dp,
        onBack = {
            onCancel()
            true
        },
    ) {
        val shown = rememberLast(question) ?: return@GlassPopup
        PopupQuestion(
            title,
            if (changed) SignInWords.TRUST_CHANGED_DETAIL else SignInWords.trustDetail("phone"),
            SignInWords.TRUST_CONFIRM,
            onConfirm = onTrust,
            onCancel = onCancel,
            modifier = Modifier.verticalScroll(rememberScrollState()),
            width = 380.dp,
        ) {
            Text(SignInWords.TRUST_HOST, style = OctoType.caption, color = OctoColors.TextMuted, modifier = Modifier.padding(top = 16.dp))
            Text(shown.host, style = OctoType.bodySmall, color = OctoColors.TextPrimary)
            Text(SignInWords.TRUST_FINGERPRINT, style = OctoType.caption, color = OctoColors.TextMuted, modifier = Modifier.padding(top = 12.dp))
            Text(
                formatFingerprint(shown.fingerprint),
                style = OctoType.caption.copy(fontFamily = FontFamily.Monospace),
                color = OctoColors.TextPrimary,
            )
        }
    }
}
