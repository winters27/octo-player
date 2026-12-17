// The heads-up sheet a service tile opens before anything leaves the app: where it goes, the
// four steps on TuneMyMusic for that service, what to bring back and how on this platform, and
// its two buttons. The words are imports.guide.* in the catalog, equal to the server's
// docs/import-guide{,.ru}.json (pinned in fixtures/). `{service}` is the service's name and
// `{tile}` the words on TuneMyMusic's tile for it, the name when the server sends none.
package app.winters.octo.ui.imports

import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.ImportServiceLink

enum class GuidePlatform { Android, Desktop }

data class ImportGuide(
    val title: String,
    val line: String,
    val steps: List<String>,
    val back: String,
    val open: String,
    val notNow: String,
)

fun importGuide(service: ImportServiceLink, platform: GuidePlatform): ImportGuide {
    val tile = service.tile.trim().ifEmpty { service.name }
    return ImportGuide(
        title = OctoStrings.t("imports.guide.title", "service" to service.name),
        line = OctoStrings.t("imports.guide.line"),
        steps = listOf(
            OctoStrings.t("imports.guide.step_pick", "tile" to tile),
            OctoStrings.t("imports.guide.step_sign_in", "service" to service.name),
            OctoStrings.t("imports.guide.step_export"),
            OctoStrings.t("imports.guide.step_save"),
        ),
        back = when (platform) {
            GuidePlatform.Android -> OctoStrings.t("imports.guide.back_android")
            GuidePlatform.Desktop -> OctoStrings.t("imports.guide.back_desktop")
        },
        open = OctoStrings.t("imports.guide.open"),
        notNow = OctoStrings.t("imports.guide.not_now"),
    )
}
