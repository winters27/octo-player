package app.winters.octo.desktop.nav

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntRect
import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.ui.family.AUDIO_QUALITY

// The keys of Settings' pages, which links and the command search open.
object SettingsKey {
    const val Playback = "playback"
    const val Sound = "sound"
    const val Radio = "radio"
    const val Lyrics = "lyrics"
    const val Servers = "servers"
    const val Quality = "quality"
    const val Offline = "offline"
    const val Listening = "listening"
    const val Look = "look"
    const val Home = "home"
    const val System = "system"
    const val Keys = "keys"
    const val Discord = "discord"
    const val About = "about"
}

// One page of Settings: its key, its name, and other words the command
// search finds it by.
data class SettingsPageInfo(val key: String, val name: String, val words: String = "")

// Settings' pages in the order they are listed. The window page has no
// startup card off Windows, so it is named for the window alone there; the
// Discord page is only in builds with Discord.
fun settingsPages(windows: Boolean, discord: Boolean): List<SettingsPageInfo> {
    val ru = OctoStrings.currentLocale == OctoLocale.Ru
    return listOfNotNull(
        SettingsPageInfo(SettingsKey.Playback, OctoStrings.t("settings.page.playback"), "autoplay queue ends library only songs found online between songs crossfade speed pitch tempo blend transitions automix воспроизведение кроссфейд автомикс"),
        SettingsPageInfo(SettingsKey.Sound, OctoStrings.t("settings.page.sound"), "equalizer eq loudness volume balance crossfeed headphone correction output звук эквалайзер громкость"),
        SettingsPageInfo(SettingsKey.Radio, OctoStrings.t("settings.page.radio"), "song radio live radio stations on your server discovery adventure variety tuning радио станции"),
        SettingsPageInfo(SettingsKey.Lyrics, OctoStrings.t("settings.page.lyrics"), "lyrics online lrclib timing bloom тексты песен"),
        SettingsPageInfo(SettingsKey.Servers, OctoStrings.t("settings.page.servers"), "server account update scan read again sign out серверы аккаунт"),
        SettingsPageInfo(SettingsKey.Quality, if (ru) OctoStrings.t("settings.page.audio_quality") else AUDIO_QUALITY, "stream quality bitrate at home away качество звука битрейт"),
        SettingsPageInfo(SettingsKey.Offline, OctoStrings.t("settings.page.streaming"), "offline kept on this computer downloads start playing after buffer офлайн загрузки стриминг"),
        SettingsPageInfo(SettingsKey.Listening, if (ru) OctoStrings.t("settings.page.listening") else "Plays and sync", "listening report plays history scrobble carry the queue devices прослушивание скробблинг"),
        SettingsPageInfo(SettingsKey.Look, OctoStrings.t("settings.page.appearance"), "look theme language russian accent text size window background ambience full player covers motion оформление тема язык русский"),
        SettingsPageInfo(SettingsKey.Home, OctoStrings.t("settings.page.home"), "home shelves sections edit home главная разделы"),
        SettingsPageInfo(SettingsKey.System, OctoStrings.t(if (windows) "settings.page.system_windows" else "settings.page.system"), "system window title bar tray startup mini player окно автозапуск мини-плеер"),
        SettingsPageInfo(SettingsKey.Keys, OctoStrings.t("settings.page.keys"), "keys keyboard shortcuts hotkeys global клавиатура клавиши"),
        if (discord) SettingsPageInfo(SettingsKey.Discord, OctoStrings.t("settings.page.discord"), "discord rich presence status friends") else null,
        SettingsPageInfo(SettingsKey.About, if (ru) OctoStrings.t("settings.page.about") else "About Octo", "about version updates help license polyform noncommercial trademark о приложении версия лицензия"),
    )
}

// The page Settings opens on before any other was shown.
const val FIRST_SETTINGS_PAGE = SettingsKey.Playback

// Where in Settings something is: a page, and the row on it to bring into
// view, if any.
data class SettingsPlace(val page: String, val row: String? = null)

// The sections the Sound page had of its own, now rows of Settings' Sound
// page; its crossfade and speed are on Playback.
private val SoundSections = setOf("output", "eq", "loudness", "balance", "crossfeed", "correction")

// Where a section of the old Sound page is in Settings now.
fun soundSectionPlace(key: String): SettingsPlace = when (key) {
    "playback" -> SettingsPlace(SettingsKey.Playback, "crossfade")
    in SoundSections -> SettingsPlace(SettingsKey.Sound, key)
    else -> SettingsPlace(SettingsKey.Sound)
}

// A row to bring into view; `nonce` is new each time, so the same row
// asked for again is brought into view again.
data class SettingsTarget(val row: String, val nonce: Long)

// What Settings shows: its page, the row asked for, and what its search
// field holds. The app keeps it for the window's life; the search is
// cleared and the row let go on leaving Settings.
@Stable
class SettingsUi {
    var page by mutableStateOf(FIRST_SETTINGS_PAGE)
    var target by mutableStateOf<SettingsTarget?>(null)
        private set
    var query by mutableStateOf("")

    // Whether the keyboard is in Settings' search field; the field sets it.
    var searchHasKeyboard by mutableStateOf(false)

    // Where the page shown sits in the window, which a question asked
    // from it is centered in; set by the page as it is laid out.
    var column by mutableStateOf<IntRect?>(null)

    private var nonce = 0L

    // Asks for a row to come into view, or with null for none.
    fun aim(row: String?) {
        target = row?.let { SettingsTarget(it, ++nonce) }
    }
}
