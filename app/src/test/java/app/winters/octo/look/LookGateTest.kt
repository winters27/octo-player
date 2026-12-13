package app.winters.octo.look

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

// Holds the line that keeps screens from forking: which look is on is read
// by the parts below and by nothing else, and a screen takes no Material
// part of its own beyond the plumbing every look shares.
class LookGateTest {
    private val sources = File(System.getProperty("octo.mainSources")!!)

    private fun files(): List<Pair<String, String>> = sources.walkTopDown()
        .filter { it.extension == "kt" }
        .map { it.relativeTo(sources).invariantSeparatorsPath.removePrefix("app/winters/octo/") to it.readText() }
        .toList()

    @Test
    fun onlyThePartsAskWhichLookIsOn() {
        val asking = files().filter { (_, words) -> "LocalLookKit" in words }.map { it.first }.toSet()
        assertEquals(LookAwareParts, asking)
    }

    @Test
    fun screensTakeNoMaterialPartOfTheirOwn() {
        val reaching = files()
            .filter { (path, _) -> !path.startsWith("ui/material/") && path != "theme/AppLook.kt" }
            .flatMap { (path, words) -> MaterialImport.findAll(words).map { path to it.groupValues[1] } }
            .filter { (_, part) -> part !in SharedPlumbing }
            .toSet()
        assertEquals(AlreadyReaching, reaching)
    }
}

private val MaterialImport = Regex("""^import androidx\.compose\.material3\.([A-Za-z.]+)""", RegexOption.MULTILINE)

private val LookAwareParts = setOf(
    "ambient/AmbientLayer.kt",
    "ui/common/Layout.kt",
    "ui/common/PageHeader.kt",
    "ui/common/PlayControls.kt",
    "ui/common/QuietButton.kt",
    "ui/nav/BottomBar.kt",
    "ui/settings/AppearancePage.kt",
    "ui/settings/SettingsScreen.kt",
    "ui/settings/rows/SettingsRows.kt",
)

private val SharedPlumbing = setOf(
    "Text", "Icon", "CircularProgressIndicator", "LocalContentColor", "ExperimentalMaterial", "pulltorefresh.PullToRefreshBox",
    "SwipeToDismissBox", "SwipeToDismissBoxValue", "rememberSwipeToDismissBoxState",
)

private val AlreadyReaching = setOf(
    "ui/common/UpgradeSpaceScreen.kt" to "Button",
    "ui/common/UpgradeSpaceScreen.kt" to "MaterialTheme",
    "ui/common/UpgradeSpaceScreen.kt" to "Surface",
    "ui/family/FamilySheets.kt" to "IconButton",
    "ui/liveradio/LiveRadioParts.kt" to "IconButton",
    "ui/server/RadioStationsScreen.kt" to "IconButton",
    "ui/server/SharesScreen.kt" to "IconButton",
)
