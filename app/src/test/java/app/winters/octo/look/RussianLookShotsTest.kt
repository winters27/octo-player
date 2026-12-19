package app.winters.octo.look

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import app.winters.octo.i18n.AppLanguage
import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.theme.AppLook
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.ui.settings.SettingsPage
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.experimental.LazyApplication

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LazyApplication(LazyApplication.LazyLoad.ON)
@Config(sdk = [35], qualifiers = LOOK_PHONE, shadows = [WallpaperColors::class, SongUnderWay::class], instrumentedPackages = ["androidx.compose.material3", "app.winters.octo.playback"])
class RussianLookShotsTest {
    init {
        preparePhone()
    }

    @get:Rule
    val rule = createEmptyComposeRule()

    private val stage = LookStage(rule)

    @Before
    fun asked() = assumeTrue(shotsAsked())

    @After
    fun close() {
        stage.close()
        OctoStrings.setLocale(OctoLocale.En)
    }

    @Test
    fun captureRussianOctoAndMaterialScreens() {
        stage.open { app ->
            app.languages.pick(AppLanguage.Ru)
            app.themes.pick(ThemeChoice.Octo)
        }
        val homeTab = OctoStrings.t("nav.home")
        val searchTab = OctoStrings.t("nav.search")
        val libraryTab = OctoStrings.t("nav.library")
        val settingsTab = OctoStrings.t("nav.settings")

        stage.tab(homeTab)
        stage.tab(homeTab)
        stage.shoot("ru", "ru_android_home")

        stage.tap("Harbor Lights")
        stage.shoot("ru", "ru_android_album")

        stage.tab(searchTab)
        stage.shoot("ru", "ru_android_search")

        stage.tab(libraryTab)
        stage.shoot("ru", "ru_android_library")

        stage.tab(settingsTab)
        stage.tab(settingsTab)
        stage.shoot("ru", "ru_android_settings")

        stage.tap(SettingsPage.Playback.title)
        stage.shoot("ru", "ru_android_playback")
        stage.back()

        stage.scrollBy(1400f)
        stage.tap(SettingsPage.About.title)
        stage.scrollBy(1400f)
        stage.shoot("ru", "ru_android_about")
        stage.back()
        stage.scrollBy(-1400f)

        stage.tap(SettingsPage.Appearance.title)
        stage.shoot("ru", "ru_android_appearance")

        stage.tap(OctoStrings.t("lang.row_title"))
        val octoRoots = rule.onAllNodes(isRoot()).fetchSemanticsNodes()
        val octoEnglish = rule.onAllNodes(hasText("English")).fetchSemanticsNodes(atLeastOneRootRequired = false)
        check(octoEnglish.isNotEmpty() && octoRoots.size > 1) {
            "Octo language picker did not open: roots=${octoRoots.size}, english=${octoEnglish.size}"
        }
        stage.back()

        stage.tab(homeTab)
        stage.tab(homeTab)
        stage.openPlayer()
        stage.shoot("ru", "ru_android_player")
        stage.back()
        val showTabsLabel = OctoStrings.t("player.show_tabs")
        val showTabs = SemanticsMatcher("shows tabs") { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(showTabsLabel) == true }
        if (rule.onAllNodes(showTabs).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()) {
            rule.onAllNodes(showTabs).onFirst().performSemanticsAction(SemanticsActions.OnClick)
            stage.settle()
        }

        // Material You in Russian
        stage.change { it.themes.pickLook(AppLook.Material) }
        stage.tab(homeTab)
        stage.tab(homeTab)
        stage.shoot("ru", "ru_android_material_home")

        stage.tab(settingsTab)
        stage.tab(settingsTab)
        stage.tap(SettingsPage.Appearance.title)
        stage.shoot("ru", "ru_android_material_appearance")

        stage.tap(OctoStrings.t("lang.row_title"))
        val materialRoots = rule.onAllNodes(isRoot()).fetchSemanticsNodes()
        val materialEnglish = rule.onAllNodes(hasText("English")).fetchSemanticsNodes(atLeastOneRootRequired = false)
        check(materialEnglish.isNotEmpty() && materialRoots.size > 1) {
            "Material language picker did not open: roots=${materialRoots.size}, english=${materialEnglish.size}"
        }
        stage.shoot("ru", "ru_android_material_language_picker", softwareOverlay = true)
    }
}
