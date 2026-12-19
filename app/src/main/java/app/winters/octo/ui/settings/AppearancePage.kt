package app.winters.octo.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.winters.octo.ambient.AmbienceViewModel
import app.winters.octo.ambient.AmbientArea
import app.winters.octo.ambient.AmbientPrefs
import app.winters.octo.ambient.AmbientPreview
import app.winters.octo.ambient.AmbientStrength
import app.winters.octo.covers.PlaylistCoverStyle
import app.winters.octo.covers.playlistCoverStyleHelp
import app.winters.octo.covers.playlistCoverStyleName
import app.winters.octo.design.LocalLookKit
import app.winters.octo.design.OctoIcons
import app.winters.octo.home.DefaultHomeSections
import app.winters.octo.home.homeSectionsSummary
import app.winters.octo.i18n.AppLanguage
import app.winters.octo.i18n.LANGUAGE_CHOICE_OFFERED
import app.winters.octo.i18n.LocalLanguageStore
import app.winters.octo.i18n.LocalOctoStrings
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.ui.nav.HomeSectionsRoute
import androidx.navigation3.runtime.NavKey
import app.winters.octo.player.PlayerPrefs
import app.winters.octo.player.PlayerSettings
import app.winters.octo.playlists.PlaylistArtSettings
import app.winters.octo.theme.LocalActiveTheme
import app.winters.octo.theme.LocalDeviceDark
import app.winters.octo.theme.LocalThemeStore
import app.winters.octo.ui.common.Choice
import app.winters.octo.ui.common.ChoiceRequest
import app.winters.octo.ui.common.LocalChoiceSheet
import app.winters.octo.ui.settings.rows.ActionRow
import app.winters.octo.ui.settings.rows.ChoiceRow
import app.winters.octo.ui.settings.rows.SettingsGroup
import app.winters.octo.ui.settings.rows.SettingsPageFrame
import app.winters.octo.ui.settings.rows.SwitchRow
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private fun strengthChoices(): Map<AmbientStrength, Choice> = mapOf(
    AmbientStrength.Off to Choice(OctoStrings.t("common.off"), OctoStrings.t("settings.ambient_off_help")),
    AmbientStrength.Subtle to Choice(OctoStrings.t("settings.ambient_subtle"), OctoStrings.t("settings.ambient_subtle_help")),
    AmbientStrength.Rich to Choice(OctoStrings.t("settings.ambient_rich"), OctoStrings.t("settings.ambient_rich_help")),
)

// Whether playlists show designed covers or their album mosaics.
@HiltViewModel
class PlaylistCoversViewModel @Inject constructor(private val settings: PlaylistArtSettings) : ViewModel() {
    val style: StateFlow<PlaylistCoverStyle> = settings.style.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlaylistCoverStyle.Designed)

    fun setStyle(style: PlaylistCoverStyle) {
        viewModelScope.launch { settings.setStyle(style) }
    }
}

// The Octo-wide switch for less movement.
@HiltViewModel
class MotionViewModel @Inject constructor(private val settings: PlayerSettings) : ViewModel() {
    val prefs: StateFlow<PlayerPrefs> = settings.prefs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlayerPrefs())

    fun setReduceMotion(on: Boolean) {
        viewModelScope.launch { settings.setReduceMotion(on) }
    }
}

// How the app looks: the theme, the accent, the artwork's colors glowing behind the
// pages, how strongly and where, Home's sections, the player's background, and how
// much moves.
@Composable
fun AppearancePage(
    onOpen: (NavKey) -> Unit,
    onBack: () -> Unit,
    highlight: String?,
    vm: AmbienceViewModel = hiltViewModel(),
    motion: MotionViewModel = hiltViewModel(),
    covers: PlaylistCoversViewModel = hiltViewModel(),
    home: HomeSectionsViewModel = hiltViewModel(),
) {
    val prefs = vm.prefs.collectAsStateWithLifecycle().value ?: AmbientPrefs()
    val sections by home.sections.collectAsStateWithLifecycle()
    val motionPrefs by motion.prefs.collectAsStateWithLifecycle()
    val coverStyle by covers.style.collectAsStateWithLifecycle()
    val sheet = LocalChoiceSheet.current

    val themes = LocalThemeStore.current
    val languages = LocalLanguageStore.current
    val strings = LocalOctoStrings.current
    val own = LocalLookKit.current == null
    val deviceDark = LocalDeviceDark.current
    val strengths = strengthChoices()
    var showCustomColor by rememberSaveable { mutableStateOf(false) }
    var customSheetSession by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(own) { if (own) showCustomColor = false }

    SettingsPageFrame(SettingsPage.Appearance.title, onBack, highlight) {
        if (themes != null) {
            SettingsGroup { ThemePicker(themes, deviceDark) }
        }
        if (!own && themes != null) {
            SettingsGroup {
                MaterialColorRows(themes, deviceDark) {
                    customSheetSession++
                    showCustomColor = true
                }
            }
        }
        if (languages != null && LANGUAGE_CHOICE_OFFERED) {
            val selectedLanguage by languages.language.collectAsStateWithLifecycle()
            val systemLocale = languages.resolvedSystemLocale
            val options = AppLanguage.entries
            SettingsGroup(title = strings["lang.title"], icon = OctoIcons.Globe) {
                ChoiceRow(
                    SettingsIndex.Language,
                    value = strings.choiceLabel(selectedLanguage, systemLocale),
                    helper = strings["lang.helper"],
                    answers = options.map { strings.choiceLabel(it, systemLocale) },
                    onClick = {
                        sheet.show(
                            ChoiceRequest(
                                SettingsIndex.Language.title,
                                options.map { Choice(strings.choiceLabel(it, systemLocale)) },
                                options.indexOf(selectedLanguage),
                            ) { languages.pick(options[it]) },
                        )
                    },
                )
            }
        }
        if (own) {
            SettingsGroup {
                AccentPicker(LocalActiveTheme.current)
                GlassTintRow()
            }
            AmbientPreview(prefs.strength, Modifier.padding(horizontal = 16.dp))
            SettingsGroup {
                ChoiceRow(SettingsIndex.Ambient, value = strengths.getValue(prefs.strength).label, answers = AmbientStrength.entries.map { strengths.getValue(it).label }, onClick = {
                    val options = AmbientStrength.entries
                    sheet.show(
                        ChoiceRequest(SettingsIndex.Ambient.title, options.map(strengths::getValue), options.indexOf(prefs.strength)) {
                            vm.setStrength(options[it])
                        },
                    )
                })
            }
        }
        if (own && prefs.strength != AmbientStrength.Off) {
            SettingsGroup(title = strings["settings.ambient_where"], icon = OctoIcons.Layout) {
                SwitchRow(SettingsIndex.AmbientHome, prefs.home, { vm.setArea(AmbientArea.Home, it) })
                SwitchRow(
                    SettingsIndex.AmbientLibrary,
                    prefs.library,
                    { vm.setArea(AmbientArea.Library, it) },
                )
                SwitchRow(SettingsIndex.AmbientSearch, prefs.search, { vm.setArea(AmbientArea.Search, it) })
                SwitchRow(SettingsIndex.AmbientSettings, prefs.settings, { vm.setArea(AmbientArea.Settings, it) })
                SwitchRow(SettingsIndex.AmbientBar, prefs.bar, vm::setBar, helper = strings["settings.ambient_bar_helper"])
                SwitchRow(
                    SettingsIndex.AmbientPageArtwork,
                    prefs.pageArtwork,
                    vm::setPageArtwork,
                    helper = strings["settings.ambient_page_artwork_helper"],
                )
            }
        }
        SettingsGroup(title = strings["nav.home"], icon = OctoIcons.Home) {
            ActionRow(
                SettingsIndex.HomeSections,
                onClick = { onOpen(HomeSectionsRoute) },
                helper = homeSectionsSummary(sections ?: DefaultHomeSections),
            )
        }
        PlayerBackgroundSection()
        SettingsGroup(title = strings["nav.playlists"], icon = OctoIcons.Playlists) {
            ChoiceRow(SettingsIndex.PlaylistCovers, value = playlistCoverStyleName(coverStyle), answers = PlaylistCoverStyle.entries.map(::playlistCoverStyleName), onClick = {
                val options = PlaylistCoverStyle.entries
                sheet.show(
                    ChoiceRequest(
                        SettingsIndex.PlaylistCovers.title,
                        options.map { Choice(playlistCoverStyleName(it), playlistCoverStyleHelp(it)) },
                        options.indexOf(coverStyle),
                    ) { covers.setStyle(options[it]) },
                )
            })
        }
        SettingsGroup(title = strings["settings.motion"], icon = OctoIcons.Sparkle) {
            SwitchRow(
                SettingsIndex.ReduceMotion,
                checked = motionPrefs.reduceMotion,
                onChange = motion::setReduceMotion,
                helper = strings["settings.reduce_motion_helper"],
            )
        }
    }
    if (themes != null) {
        val materialColor by themes.materialColor.collectAsState()
        MaterialCustomColorSheet(
            visible = showCustomColor && !own,
            session = customSheetSession,
            current = materialColor,
            deviceDark = deviceDark,
            onPick = themes::pickMaterialCustom,
            onDismiss = { showCustomColor = false },
        )
    }
}
