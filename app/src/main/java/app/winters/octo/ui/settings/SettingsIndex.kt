package app.winters.octo.ui.settings

import app.winters.octo.discovery.LIBRARY_ONLY_SETTING
import app.winters.octo.playback.START_AFTER_SETTING
import app.winters.octo.playback.STREAM_FORMAT_HELP
import app.winters.octo.playback.STREAM_FORMAT_TITLE
import app.winters.octo.radio.SONG_RADIO

import app.winters.octo.covers.PLAYLIST_COVERS_SETTING
import app.winters.octo.animated.AnimatedArtSetting
import app.winters.octo.diagnostics.BugDetailsWords
import app.winters.octo.i18n.LANGUAGE_CHOICE_OFFERED
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.theme.AppLook
import app.winters.octo.ui.search.rankSettings
import kotlinx.serialization.Serializable

// The pages Settings opens, in the order the front page lists them.
@Serializable
enum class SettingsPage(private val titleKey: String) {
    Playback("settings.page.playback"),
    Sound("settings.page.sound"),
    Radio("settings.page.radio"),
    Appearance("settings.page.appearance"),
    Library("settings.page.library"),
    Server("settings.page.server"),
    Streaming("settings.page.streaming"),
    AudioQuality("settings.page.audio_quality"),
    Lyrics("settings.page.lyrics"),
    Scrobbling("settings.page.scrobbling"),
    Backup("settings.page.backup"),
    About("settings.page.about");

    val title: String get() = OctoStrings.t(titleKey)
}

// One setting as search finds it: the page it is on, the part of the page
// when there is one, its title, a line about it, and other words people
// might look for it by. The id marks its row, so search can point at it.
class SettingEntry(
    val id: String,
    val page: SettingsPage,
    title: String,
    summary: String = "",
    val keywords: List<String> = emptyList(),
    section: String? = null,
    private val titleKey: String? = null,
    private val summaryKey: String? = null,
    private val sectionKey: String? = null,
) {
    private val rawTitle: String = title
    private val rawSummary: String = summary
    private val rawSection: String? = section

    val title: String get() = titleKey?.let { OctoStrings.t(it) } ?: rawTitle
    val summary: String get() = summaryKey?.let { OctoStrings.t(it) } ?: rawSummary
    val section: String? get() = sectionKey?.let { OctoStrings.t(it) } ?: rawSection

    // Where it lives, for a search result: "Appearance · Where it shows".
    val place: String get() = listOfNotNull(page.title, section).joinToString(" · ")

    override fun equals(other: Any?): Boolean = other is SettingEntry &&
        id == other.id && page == other.page && rawTitle == other.rawTitle &&
        rawSummary == other.rawSummary && keywords == other.keywords && rawSection == other.rawSection

    override fun hashCode(): Int = listOf(id, page, rawTitle, rawSummary, keywords, rawSection).hashCode()

    override fun toString(): String = "SettingEntry(id=$id, page=$page, title=$title)"
}

// The Radio page's part for the stations on the air; the other is SONG_RADIO.
const val LIVE_RADIO = "Live radio"

// Every setting, written down once. The rows take their titles from here,
// so what search finds is always what the page shows.
object SettingsIndex {
    private val registered = mutableListOf<SettingEntry>()

    private fun add(
        id: String,
        page: SettingsPage,
        title: String,
        summary: String = "",
        keywords: List<String> = emptyList(),
        section: String? = null,
        titleKey: String? = null,
        summaryKey: String? = null,
        sectionKey: String? = null,
    ): SettingEntry = SettingEntry(id, page, title, summary, keywords, section, titleKey, summaryKey, sectionKey).also { registered += it }

    // Playback. Between songs keeps the id the Crossfade switch had, and the
    // rows under it keep theirs.
    val BetweenSongs = add(
        "crossfade", SettingsPage.Playback, "Between songs", "Gapless, Crossfade or Automix",
        listOf("crossfade", "gapless", "automix", "blend", "mix", "transition", "dj", "smart transitions", "between songs", "fade", "кроссфейд", "автомикс", "без пауз"),
        titleKey = "between_songs.title", summaryKey = "between_songs.summary",
    )
    val CrossfadeLength = add(
        "crossfade_length", SettingsPage.Playback, "Length", "How many seconds a crossfade lasts",
        listOf("fade", "seconds", "duration", "crossfade length", "longest blend", "длительность"),
        titleKey = "settings.crossfade_length",
    )
    val CrossfadeCurve = add(
        "crossfade_curve", SettingsPage.Playback, "Crossfade curve", "How one song fades into the next",
        listOf("fade", "curve", "shape", "linear", "equal power", "s-curve", "logarithmic", "mix", "dj", "transition", "кривая"),
        titleKey = "settings.crossfade_curve",
    )
    val FilterSweeps = add(
        "filter_sweeps", SettingsPage.Playback, "Filter sweeps", "Songs thin out as they cross",
        listOf("filter", "sweep", "bass", "eq", "dj", "фильтры"),
        titleKey = "settings.filter_sweeps",
    )
    val MatchTempo = add(
        "match_tempo", SettingsPage.Playback, "Match tempo", "The next song nudges its speed to the beat",
        listOf("tempo", "bpm", "beat", "beatmatch", "speed", "темп"),
        titleKey = "settings.match_tempo",
    )
    val Speed = add(
        "speed", SettingsPage.Playback, "Speed", "How fast music plays, and its pitch",
        listOf("tempo", "pitch", "faster", "slower", "rate", "semitones", "скорость"),
        titleKey = "settings.speed",
    )
    val SkipSilence = add(
        "skip_silence", SettingsPage.Playback, "Skip silence", "Quiet stretches inside songs are skipped",
        listOf("quiet", "gaps", "silent", "тишина"),
        titleKey = "settings.skip_silence",
    )
    val SongSwipe = add(
        "swipe_action", SettingsPage.Playback, "Swipe right", "Play it next or add it to the end of the queue",
        listOf("swipe", "gesture", "play next", "add to queue", "queue", "row", "song", "свайп"),
        section = "Queue", titleKey = "settings.swipe_right", sectionKey = "settings.queue",
    )
    val Autoplay = add(
        "autoplay", SettingsPage.Playback, "Autoplay", "Similar songs keep playing when the queue ends",
        listOf("similar", "continue", "endless", "radio", "queue", "автовоспроизведение"),
        section = "Queue", titleKey = "settings.autoplay", summaryKey = "settings.autoplay_summary", sectionKey = "settings.queue",
    )
    val ResumeWired = add(
        "resume_wired", SettingsPage.Playback, "Resume when headphones connect", "Plays again when a cable goes back in",
        listOf("headphones", "cable", "wired", "usb", "plug", "наушники"),
        section = "Headphones", titleKey = "settings.resume_wired", sectionKey = "settings.headphones",
    )
    val ResumeBluetooth = add(
        "resume_bluetooth", SettingsPage.Playback, "Resume when Bluetooth connects", "Plays again when Bluetooth reconnects",
        listOf("bluetooth", "speaker", "car", "headphones", "блютуз"),
        section = "Headphones", titleKey = "settings.resume_bluetooth", sectionKey = "settings.headphones",
    )
    val ResumeWindow = add(
        "resume_window", SettingsPage.Playback, "Resume window", "How long after disconnecting music still resumes, or resume anyway",
        listOf(
            "headphones", "earbuds", "airpods", "bluetooth", "connect", "always", "always play", "resume anyway",
            "window", "minutes", "5 minutes", "10 minutes", "30 minutes", "1 hour",
            "наушники", "блютуз", "всегда", "все равно", "всё равно", "все равно продолжать", "минут", "час", "1 час", "окно", "возобновление",
        ),
        section = "Headphones", titleKey = "settings.resume_window", summaryKey = "settings.resume_window_summary", sectionKey = "settings.headphones",
    )

    val CastRenderers = add(
        "cast_renderers", SettingsPage.Playback, "Show TVs and speakers (DLNA)", "Smart TVs, receivers and streamers on the Wi-Fi",
        listOf("cast", "casting", "dlna", "upnp", "renderer", "tv", "speaker", "receiver", "streamer", "devices", "трансляция"),
        section = "Casting", titleKey = "settings.cast_renderers", sectionKey = "settings.casting",
    )
    val CastKeepPlaying = add(
        "cast_keep_playing", SettingsPage.Playback, "Keep playing on the phone when casting ends", "Otherwise the music pauses",
        listOf("cast", "casting", "chromecast", "tv", "speaker", "disconnect", "resume", "phone", "трансляция"),
        section = "Casting", titleKey = "settings.cast_keep_playing", sectionKey = "settings.casting",
    )

    val RemoteControl = add(
        "remote_control", SettingsPage.Playback, "Remote control", "Control playback across your devices signed into this server.",
        listOf("connect", "octo connect", "devices", "remote", "control", "other devices", "computer", "transfer", "move playback", "пульт", "устройства"),
        section = "Devices", titleKey = "connect.setting_title", summaryKey = "connect.setting_note", sectionKey = "connect.setting_group",
    )
    val RemotePauseElsewhere = add(
        "remote_pause_elsewhere", SettingsPage.Playback, "Play separately", "Play here without pausing other devices or being paused by them.",
        listOf("play separately", "separate", "independent", "connect", "devices", "remote", "pause", "another device", "other device", "elsewhere", "single", "one device", "stop here", "отдельно", "пауза", "устройство"),
        section = "Devices", titleKey = "connect.play_separately", summaryKey = "connect.play_separately_note", sectionKey = "connect.setting_group",
    )
    val RemoteDeviceName = add(
        "remote_device_name", SettingsPage.Playback, "Device name", "How this phone shows on your other devices.",
        listOf("connect", "devices", "name", "rename", "phone name", "имя"),
        section = "Devices", titleKey = "connect.setting_name", summaryKey = "connect.setting_name_note_phone", sectionKey = "connect.setting_group",
    )

    // Radio: Octo's song radio, made from your music, and live radio, the
    // stations on the air
    val RadioDiscovery = add(
        "radio_discovery", SettingsPage.Radio, "Discovery", "How much of a song radio comes from outside your library",
        listOf("radio", "song radio", "start radio", "autoplay", "new music", "outside", "library only", "discover"), section = SONG_RADIO,
    )
    val RadioAdventure = add(
        "radio_adventure", SettingsPage.Radio, "Adventure", "How far a song radio strays from the song it started from",
        listOf("radio", "song radio", "start radio", "autoplay", "focused", "wander", "deep cuts", "similar"), section = SONG_RADIO,
    )
    val RadioVariety = add(
        "radio_variety", SettingsPage.Radio, "Artist variety", "How soon an artist or album comes back",
        listOf("radio", "song radio", "autoplay", "repeat", "spacing", "artist", "album"), section = SONG_RADIO,
    )
    val RadioFavorites = add(
        "radio_favorites", SettingsPage.Radio, "Favorites more often", "Hearted and 4 or 5 star songs come around more",
        listOf("radio", "song radio", "autoplay", "favorite", "hearted", "rating", "stars"), section = SONG_RADIO,
    )
    val LiveRadioNear = add(
        "live_radio_near", SettingsPage.Radio, "Find stations near you", "Live stations on the air around a place, to play or keep",
        listOf("live radio", "radio", "stations", "fm", "am", "local", "near me", "nearby", "internet radio", "location", "place", "kept"),
        section = LIVE_RADIO,
    )
    val RadioStations = add(
        "radio_stations", SettingsPage.Radio, "Stations on your server", "The live stations your server keeps, for everyone on it",
        listOf("live radio", "radio", "radio stations", "internet radio", "streams", "add a station", "server"), section = LIVE_RADIO,
    )

    // Sound, which has a page of its own
    val SoundPerOutput = add(
        "sound_per_output", SettingsPage.Sound, "Sound for each output", "Headphones and speakers keep their own sound",
        listOf("bluetooth", "speaker", "device", "output", "вывод звука"), titleKey = "sound.per_output",
    )
    val Equalizer = add(
        "sound_equalizer", SettingsPage.Sound, "Equalizer", "Shape the sound, with presets",
        listOf("eq", "bass", "treble", "presets", "bands", "filters", "звук", "эквалайзер", "бас"), titleKey = "sound.equalizer",
    )
    val Loudness = add(
        "sound_loudness", SettingsPage.Sound, "Loudness", "Even out the volume between songs",
        listOf("volume", "levelling", "leveling", "normalize", "replaygain", "preamp", "громкость"), titleKey = "sound.loudness",
    )
    val Balance = add(
        "sound_balance", SettingsPage.Sound, "Balance", "Left and right",
        listOf("left", "right", "channel", "mono", "баланс"), titleKey = "sound.balance",
    )
    val Crossfeed = add(
        "sound_crossfeed", SettingsPage.Sound, "Crossfeed", "Each ear hears a little of the other side, for headphones",
        listOf("headphones", "stereo", "speakers", "fatigue", "bs2b", "chu moy", "meier", "blend", "кроссфид"), titleKey = "sound.crossfeed",
    )
    val HeadphoneCorrection = add(
        "sound_correction", SettingsPage.Sound, "Headphone correction", "A correction for the headphones in use",
        listOf("headphones", "correction", "profile", "tuning", "коррекция"), titleKey = "sound.correction",
    )

    // Appearance
    val Language = add(
        "language", SettingsPage.Appearance, "Language", "The language of every screen, menu and setting",
        listOf("language", "russian", "locale", "translation", "язык", "русский", "перевод"),
        section = "Language", titleKey = "lang.row_title", summaryKey = "lang.summary", sectionKey = "lang.title",
    )
    val Ambient = add(
        "ambient", SettingsPage.Appearance, "Ambient color from the artwork", "The artwork's colors glowing behind the pages",
        listOf("glow", "background", "colours", "colors", "theme", "strength", "подсветка", "фон"),
        titleKey = "settings.ambient", summaryKey = "settings.ambient_summary",
    )
    val AmbientHome = add(
        "ambient_home", SettingsPage.Appearance, "Home", "The glow on the home page",
        listOf("glow", "главная"), section = "Where it shows", titleKey = "settings.ambient_home", sectionKey = "settings.ambient_where",
    )
    val AmbientLibrary = add(
        "ambient_library", SettingsPage.Appearance, "Library", "The glow on library lists and pages",
        listOf("glow", "медиатека"), section = "Where it shows", titleKey = "settings.ambient_library", sectionKey = "settings.ambient_where",
    )
    val AmbientSearch = add(
        "ambient_search", SettingsPage.Appearance, "Search", "The glow on the search page",
        listOf("glow", "поиск"), section = "Where it shows", titleKey = "settings.ambient_search", sectionKey = "settings.ambient_where",
    )
    val AmbientSettings = add(
        "ambient_settings", SettingsPage.Appearance, "Settings", "The glow on these pages",
        listOf("glow", "настройки"), section = "Where it shows", titleKey = "settings.ambient_settings", sectionKey = "settings.ambient_where",
    )
    val AmbientBar = add(
        "ambient_bar", SettingsPage.Appearance, "Mini player and bar", "A trace of the song's color in the bar",
        listOf("glow", "bar", "tint", "мини-плеер", "панель"), section = "Where it shows", titleKey = "settings.ambient_bar", sectionKey = "settings.ambient_where",
    )
    val AmbientPageArtwork = add(
        "ambient_page_artwork", SettingsPage.Appearance, "Album and artist pages use their own artwork",
        "The glow follows the album or artist on the page",
        listOf("glow", "album", "artist", "cover", "обложка"), section = "Where it shows", titleKey = "settings.ambient_page_artwork", sectionKey = "settings.ambient_where",
    )
    val PlayerBackground = add(
        "immersive_background", SettingsPage.Appearance, "Player background", "What fills the player behind the lyrics",
        listOf("immersive", "wash", "artwork", "cover", "colour", "color", "blur", "classic", "mesh", "фон плеера"),
        section = "Player", titleKey = "settings.player_background", sectionKey = "settings.full_player",
    )
    val LiveBackground = add(
        "live_background", SettingsPage.Appearance, "Live background", "The player's background drifting slowly",
        listOf("player", "animated", "moving", "motion", "colours", "blur", "живой фон"),
        section = "Player", titleKey = "settings.background_live", sectionKey = "settings.full_player",
    )
    val AnimatedArt = add(
        AnimatedArtSetting.PREF_KEY, SettingsPage.Appearance, AnimatedArtSetting.TITLE, AnimatedArtSetting.ABOUT,
        listOf("animated", "cover", "artwork", "video", "loop", "apple music", "album art", "full screen", "square", "анимация обложек"),
        section = "Player", titleKey = "animated_art.title", summaryKey = "animated_art.about", sectionKey = "settings.full_player",
    )
    val BackgroundBrightnessCap = add(
        "immersive_bg_brightness_cap", SettingsPage.Appearance, "Brightness cap", "How bright the background may get, so words stay readable",
        listOf("background", "dim", "white", "readable", "яркость"),
        section = "Player", titleKey = "settings.background_brightness", sectionKey = "settings.full_player",
    )
    val BackgroundSaturation = add(
        "immersive_bg_saturation", SettingsPage.Appearance, "Saturation", "How vivid the background's colors are",
        listOf("background", "vivid", "colours", "color", "насыщенность"),
        section = "Player", titleKey = "settings.background_saturation", sectionKey = "settings.full_player",
    )
    val BackgroundContrast = add(
        "immersive_bg_contrast", SettingsPage.Appearance, "Contrast", "How far the background's light and dark parts are pushed apart",
        listOf("background", "контраст"),
        section = "Player", titleKey = "settings.background_contrast", sectionKey = "settings.full_player",
    )
    val BackgroundUseBpm = add(
        "immersive_bg_use_bpm", SettingsPage.Appearance, "Move with the beat", "The background drifts at the song's pace",
        listOf("bpm", "beats", "background", "motion", "ритм"),
        section = "Player", titleKey = "settings.background_use_bpm", sectionKey = "settings.full_player",
    )
    val BackgroundSpeed = add(
        "immersive_bg_speed", SettingsPage.Appearance, "Drift speed", "How fast the background moves",
        listOf("background", "slow", "fast", "motion", "speed", "ambience", "скорость"),
        section = "Player", titleKey = "settings.background_speed", sectionKey = "settings.full_player",
    )
    val HomeSections = add(
        "home_sections", SettingsPage.Appearance, "Home sections", "The order of Home's shelves, and which ones show",
        listOf("home", "shelves", "sections", "order", "rearrange", "reorder", "move", "hide", "show", "layout", "customize", "edit home", "главная", "разделы"),
        section = "Home", titleKey = "home.sections_title", sectionKey = "nav.home",
    )
    val PlaylistCovers = add(
        "playlist_covers", SettingsPage.Appearance, PLAYLIST_COVERS_SETTING, "Designed covers, or the covers of their albums",
        listOf("playlist", "cover", "artwork", "mosaic", "picture", "designed", "обложки плейлистов"),
        section = "Playlists", titleKey = "covers.setting", sectionKey = "nav.playlists",
    )
    val Theme = add(
        "theme", SettingsPage.Appearance, "Theme", "The colors every screen is drawn in",
        listOf(
            "theme", "light mode", "dark mode", "night", "day", "colors", "palette", "appearance",
            "material", "material you", "material 3", "dynamic color", "wallpaper",
            "тема", "оформление", "светлая", "темная", "обои",
        ),
        section = "Theme", titleKey = "settings.theme", sectionKey = "settings.theme",
    )
    val MatchSystem = add(
        "theme_match", SettingsPage.Appearance, "Match the system", "A light theme by day and a dark one by night, as the phone is set",
        listOf("match", "system", "automatic", "day", "night", "как в системе"),
        section = "Theme", titleKey = "settings.match_system", sectionKey = "settings.theme",
    )
    val AccentColor = add(
        "accent_color", SettingsPage.Appearance, "Accent color", "The color of selections, sliders, switches and buttons",
        listOf("accent", "color", "colour", "tint", "highlight", "album art", "cover", "personalize", "акцент", "цвет"),
        section = "Accent color", titleKey = "settings.accent_color", summaryKey = "settings.accent_color_summary", sectionKey = "settings.accent_color",
    )
    val GlassTint = add(
        "accent_glass", SettingsPage.Appearance, "Color the glass", "The bar, glass buttons and sheets take the accent too",
        listOf("glass", "glaze", "frosted", "bar", "tint", "accent", "color", "colour", "theme", "стекло"),
        section = "Accent color", titleKey = "settings.glass_tint", sectionKey = "settings.accent_color",
    )
    val MaterialColor = add(
        "material_color", SettingsPage.Appearance, "Color", "Choose a color for Material You, or follow album art or wallpaper",
        buildList {
            addAll(
                listOf(
                    "material", "material you", "color", "colour", "swatch", "album art", "monochrome", "slate",
                    "indigo", "teal", "emerald", "amber", "coral", "rose", "violet",
                    "цвет", "обложка", "палитра",
                ),
            )
            if (AppLook.wallpaperOffered) addAll(listOf("wallpaper", "обои"))
        },
        section = "Material You",
        titleKey = "material.color_title",
        summaryKey = if (AppLook.wallpaperOffered) "material.color_summary" else "material.color_summary_no_wallpaper",
        sectionKey = "theme.material",
    )
    val MaterialCustomColor = add(
        "material_custom_color", SettingsPage.Appearance, "Custom color", "Pick any color by hue, vibrance or hex code",
        listOf("custom", "color", "colour", "hex", "hue", "vibrance", "picker", "material you", "свой цвет", "оттенок", "насыщенность"),
        section = "Material You", titleKey = "material.custom_title", summaryKey = "material.custom_summary", sectionKey = "theme.material",
    )
    val ReduceMotion = add(
        "reduce_motion", SettingsPage.Appearance, "Reduce motion", "What moves only for show holds still",
        listOf("animation", "animations", "accessibility", "still", "calm", "motion sickness", "анимация"),
        section = "Motion", titleKey = "settings.reduce_motion", sectionKey = "settings.motion",
    )

    // Library
    val PhoneAccess = add(
        "phone_access", SettingsPage.Library, "Music access", "Whether Octo may read the music on this phone",
        listOf("permission", "allow", "storage", "files"), section = "Music on this phone",
    )
    val PhoneSongs = add(
        "phone_songs", SettingsPage.Library, "Songs", "How many songs are on this phone",
        listOf("count", "library"), section = "Music on this phone",
    )
    val Rescan = add(
        "rescan", SettingsPage.Library, "Rescan", "Look for new music on this phone",
        listOf("scan", "refresh", "find", "update", "new music"), section = "Music on this phone",
    )
    val LibraryOnly = add(
        "library_only", SettingsPage.Library, LIBRARY_ONLY_SETTING, "Leave songs found online out of albums, search, artists and radio",
        listOf("outside", "online", "found", "hide", "only", "my songs", "not in library", "discover", "медиатека", "из сети"),
        section = "Songs found online", titleKey = "settings.library_only", sectionKey = "settings.songs_found_online",
    )
    val MusicFolders = add(
        "music_folders", SettingsPage.Library, "Music folders", "Leave a folder's music out of your library",
        listOf("folders", "exclude", "hide", "include", "podcasts", "recordings", "папки"),
        titleKey = "settings.music_folders",
    )

    // Server and sync
    val ConnectServer = add(
        "connect_server", SettingsPage.Server, "Connect a server", "Add the music on your own server",
        listOf("sign in", "login", "add server", "account", "сервер", "войти"),
        titleKey = "server.connect",
    )
    val YourServers = add(
        "your_servers", SettingsPage.Server, "Your servers", "The servers kept on this phone, and the one in use",
        listOf("servers", "switch server", "several servers", "accounts", "sign out", "remove server", "in use", "серверы"),
        section = "Your servers", titleKey = "server.your_servers", sectionKey = "server.your_servers",
    )
    val AddServer = add(
        "add_server", SettingsPage.Server, "Add a server", "Keep another server here and switch to it in one tap",
        listOf("add server", "another server", "second server", "new server", "account", "добавить сервер"),
        section = "Your servers", titleKey = "server.add", sectionKey = "server.your_servers",
    )
    val ServerAddress = add(
        "server_address", SettingsPage.Server, "Address", "Where the server is",
        listOf("server", "url", "host"), section = "Connection",
    )
    val ServerConnection = add(
        "server_connection", SettingsPage.Server, "Connection", "Whether you are connected at home or away",
        listOf("home", "away", "network", "local"), section = "Connection",
    )
    val ServerUser = add(
        "server_user", SettingsPage.Server, "User", "Who is signed in",
        listOf("account", "username", "login"), section = "Connection",
    )
    val ServerMusicFolder = add(
        "server_music_folder", SettingsPage.Server, "Music folder", "Limit the library to one of the server's folders",
        listOf("server folder", "library folder", "limit"), section = "Connection",
    )
    val EditConnection = add(
        "edit_connection", SettingsPage.Server, "Edit connection", "Change the address or sign-in",
        listOf("change server", "password", "address", "sign in"), section = "Connection",
    )
    val ChangePassword = add(
        "change_password", SettingsPage.Server, "Change password", "Set a new password for your account on the server",
        listOf("password", "account", "security", "sign in"), section = "Connection",
    )
    val ServerKind = add(
        "server_kind", SettingsPage.Server, "Server", "What the server is, and what it offers",
        listOf("version", "navidrome", "octo", "subsonic", "about"), section = "Server",
    )
    val ServerAnswer = add(
        "server_answer", SettingsPage.Server, "Response time", "How quickly the server answers",
        listOf("speed", "ping", "latency", "slow"), section = "Server",
    )
    val ServerScan = add(
        "server_scan", SettingsPage.Server, "Folders", "When the server last looked for new music",
        listOf("scan", "last scan", "new music"), section = "Server",
    )
    val OctoAdmin = add(
        "octo_admin", SettingsPage.Server, "Octo admin", "What Octo is doing: services, stations and downloads",
        listOf("admin", "health", "services", "stations"), section = "Connection",
    )
    val Import = add(
        "import", SettingsPage.Server, "Bring your music", "Your music from another service, a file or a list, and keeping copies here",
        listOf(
            "import", "bring", "bring my music", "get my music", "move", "transfer", "spotify", "apple music", "youtube music", "amazon music",
            "tidal", "deezer", "qobuz", "soundcloud", "pandora", "youtube", "yandex", "yandex music", "tunemymusic", "playlists", "liked",
            "file", "csv", "paste", "missing", "download", "keep", "импорт", "перенести", "яндекс",
        ),
        section = "Connection",
        titleKey = "action.import",
        summaryKey = "imports.page.settings_summary",
    )
    val Family = add(
        "family", SettingsPage.Server, "Family", "Your plan, requests and devices, and the family's",
        listOf("family", "members", "requests", "devices", "approve", "plan", "storage", "remove", "leave", "invite", "семья"),
        section = "Connection",
        titleKey = "nav.family",
        summaryKey = "family.page.settings_summary",
    )
    val SignInElsewhere = add(
        "sign_in_elsewhere", SettingsPage.Server, "Sign in on another device", "A QR code your phone or computer scans to sign in with your login",
        listOf("qr", "scan", "another device", "phone", "computer", "sign in", "login"), section = "Connection",
    )
    val LastSynced = add(
        "last_synced", SettingsPage.Server, "Last synced", "When the server's library was last copied",
        listOf("sync", "updated"), section = "Sync",
    )
    val SyncNow = add(
        "sync_now", SettingsPage.Server, "Sync now", "Copy the server's library again",
        listOf("sync", "refresh", "update"), section = "Sync",
    )
    val QueueSync = add(
        "queue_sync", SettingsPage.Server, "Sync play queue with the server", "Pick up where another device left off",
        listOf("queue", "resume", "other device", "continue"), section = "Sync",
    )
    val ReportPlays = add(
        "report_plays", SettingsPage.Server, "Tell the server what you play",
        "Updates play counts, scrobbles, and automatic download-on-play. Off pauses all three.",
        listOf("scrobble", "report plays", "play counts", "history", "now playing", "download on play"),
        section = "Sync",
    )
    val PlaylistsToServer = add(
        "playlists_to_server", SettingsPage.Server, "Save new playlists to the server", "Playlists you make here are made there too",
        listOf("playlists", "upload", "sync"), section = "Sync",
    )
    val Shares = add(
        "shares", SettingsPage.Server, "Shared links", "Links to songs and albums you shared",
        listOf("share", "links"), section = "On the server",
    )
    val ScanServer = add(
        "scan_server", SettingsPage.Server, "Scan library now", "Ask the server to look for new music",
        listOf("scan", "refresh", "new music"), section = "On the server",
    )
    val ListeningNow = add(
        "listening_now", SettingsPage.Server, "Listening now", "Who else is playing music from the server",
        listOf("others", "users", "now playing"),
    )
    val Disconnect = add(
        "disconnect", SettingsPage.Server, "Sign out", "Sign out of the server in use, which stays in your list",
        listOf("sign out", "log out", "disconnect", "выйти"),
        titleKey = "server.sign_out",
    )

    // Streaming and downloads
    val Copies = add(
        "copies", SettingsPage.Streaming, "When a song is on the phone and the server", "Which copy plays",
        listOf("phone copy", "best quality", "duplicate", "prefer"), section = "Streaming",
    )
    // Audio quality
    val AccountHome = add(
        "account_home", SettingsPage.AudioQuality, "At home", "Your account's quality on your home network, for every app",
        listOf("quality", "bitrate", "family", "home", "account"), section = "Your account",
    )
    val AccountAway = add(
        "account_away", SettingsPage.AudioQuality, "Away from home", "Your account's quality anywhere else, for every app",
        listOf("quality", "bitrate", "family", "away", "data saver", "account"), section = "Your account",
    )
    val DeviceQuality = add(
        "device_quality", SettingsPage.AudioQuality, "This phone follows", "Your account's choice, or this app's",
        listOf("quality", "device", "family", "app"), section = "Quality on this device",
    )
    val StreamWifi = add(
        "stream_wifi", SettingsPage.AudioQuality, "Streaming on Wi-Fi", "This app's quality over Wi-Fi",
        listOf("quality", "bitrate", "kbps", "flac", "lossless", "streaming", "wifi", "качество", "битрейт"),
        section = "This app", titleKey = "quality.stream_wifi", sectionKey = "settings.this_app",
    )
    val StartAfter = add(
        "start_after", SettingsPage.Streaming, START_AFTER_SETTING, "How much of a song is ready before it starts",
        listOf("buffer", "preload", "start", "slow", "wait", "stutter", "буфер"),
        section = "Streaming", titleKey = "quality.start_after",
    )
    val StreamMobile = add(
        "stream_mobile", SettingsPage.AudioQuality, "Streaming on mobile data", "This app's quality over mobile data",
        listOf("quality", "bitrate", "kbps", "flac", "lossless", "cellular", "data saver", "streaming", "mobile", "качество", "мобильная сеть"),
        section = "This app", titleKey = "quality.stream_mobile", sectionKey = "settings.this_app",
    )
    val CacheSize = add(
        "cache_size", SettingsPage.Streaming, "Cache size", "Room for songs played lately, to play without a connection",
        listOf("storage", "offline", "space"), section = "Cache",
    )
    val FetchWifi = add(
        "fetch_wifi", SettingsPage.Streaming, "Fetch ahead on Wi-Fi", "Songs ahead in the queue saved while one plays",
        listOf("prefetch", "preload", "next songs", "offline"), section = "Cache",
    )
    val FetchMobile = add(
        "fetch_mobile", SettingsPage.Streaming, "Fetch ahead on mobile data", "Songs ahead saved on mobile data",
        listOf("prefetch", "preload", "cellular"), section = "Cache",
    )
    val ClearCache = add(
        "clear_cache", SettingsPage.Streaming, "Clear cache", "Free the room the cache takes",
        listOf("free space", "storage", "delete"), section = "Cache",
    )
    val DownloadQuality = add(
        "download_quality", SettingsPage.Streaming, "Download quality", "The file downloads come as",
        listOf("bitrate", "kbps", "flac", "lossless", "offline", "качество загрузки"),
        section = "Downloads", titleKey = "quality.download_quality", sectionKey = "downloads.title",
    )
    val DownloadFormat = add(
        "download_format", SettingsPage.Streaming, "Download format", "What smaller downloads are saved as",
        listOf("opus", "aac", "mp3", "flac", "lossless", "format", "codec", "offline", "формат"),
        section = "Downloads", titleKey = "quality.download_format", sectionKey = "downloads.title",
    )
    val StreamFormat = add(
        "stream_format", SettingsPage.AudioQuality, STREAM_FORMAT_TITLE, STREAM_FORMAT_HELP,
        listOf("opus", "aac", "mp3", "flac", "lossless", "format", "codec", "data saver", "формат"),
        section = "This app", titleKey = "quality.stream_format", sectionKey = "settings.this_app",
    )
    val WifiOnly = add(
        "wifi_only", SettingsPage.Streaming, "Download on Wi-Fi only", "Downloads wait for Wi-Fi",
        listOf("mobile data", "cellular"), section = "Downloads",
    )
    val KeepLiked = add(
        "keep_liked", SettingsPage.Streaming, "Keep Liked songs downloaded", "Liked songs follow your likes offline",
        listOf("offline", "likes", "auto download"), section = "Downloads",
    )
    val StreamOnWifi = add(
        "stream_on_wifi", SettingsPage.Streaming, "Prefer streaming on Wi-Fi", "Stream even when a song is downloaded",
        listOf("downloaded", "stream"), section = "Downloads",
    )
    val DownloadedMusic = add(
        "downloaded_music", SettingsPage.Streaming, "Downloaded music", "What is downloaded, and how much room it takes",
        listOf("downloads", "offline", "manage"), section = "Downloads",
    )

    // Lyrics
    val LyricsOnline = add(
        "lyrics_online", SettingsPage.Lyrics, "Find lyrics online", "Look lyrics up when your music has none",
        listOf("internet", "lookup", "lrclib", "synced", "words", "тексты", "текст"),
        titleKey = "lyrics.find_online",
    )
    val LyricsScreenOn = add(
        "lyrics_screen_on", SettingsPage.Lyrics, "Keep the screen on", "While lyrics show in the player",
        listOf("screen", "timeout", "awake", "display", "экран"),
        titleKey = "lyrics.keep_screen_on",
    )
    val LyricsStyle = add(
        "lyrics_style", SettingsPage.Lyrics, "Lyrics style", "Flowing, or the classic view",
        listOf("look", "flowing", "classic", "animation", "synced", "karaoke"), section = "Synced lyrics",
    )
    val LyricsEmphasis = add(
        "lyrics_fx_emphasis", SettingsPage.Lyrics, "Emphasis", "How much long notes swell letter by letter",
        listOf("bloom", "held notes", "letters", "swell"), section = "Look",
    )
    val LyricsGlow = add(
        "lyrics_fx_glow", SettingsPage.Lyrics, "Glow", "How strongly long notes glow",
        listOf("shine", "bloom", "light"), section = "Look",
    )
    val LyricsLift = add(
        "lyrics_fx_lift", SettingsPage.Lyrics, "Lift", "How far sung words rise and bob",
        listOf("rise", "bob", "bounce"), section = "Look",
    )
    val LyricsMotionSpeed = add(
        "lyrics_fx_speed", SettingsPage.Lyrics, "Motion speed", "How quickly lines move into place",
        listOf("springs", "faster", "slower", "animation"), section = "Look",
    )
    val LyricsInactiveScale = add(
        "lyrics_fx_inactive_scale", SettingsPage.Lyrics, "Inactive line size", "How big the lines not being sung are",
        listOf("scale", "size", "smaller", "other lines"), section = "Look",
    )
    val LyricsFade = add(
        "lyrics_fx_fade", SettingsPage.Lyrics, "Fill softness", "How soft the edge of the word fill is",
        listOf("wipe", "gradient", "edge", "soft", "sweep"), section = "Look",
    )
    val LyricsCascade = add(
        "lyrics_fx_cascade", SettingsPage.Lyrics, "Ripple", "How far apart lines start moving",
        listOf("cascade", "stagger", "wave"), section = "Look",
    )
    val LyricsKeepCompleted = add(
        "lyrics_keep_completed", SettingsPage.Lyrics, "Keep sung lines visible", "Lines already sung stay faintly on screen",
        listOf("history", "past", "completed", "previous"), section = "Look",
    )
    val LyricsBloomFast = add(
        "lyrics_bloom_fast", SettingsPage.Lyrics, "Bloom fast singing", "A word held long for its line swells and glows too",
        listOf("glow", "bloom", "rap", "fast", "swell", "emphasis", "текст"), section = "Look", titleKey = "lyrics.bloom_fast",
    )
    val LyricsArc = add(
        "lyrics_arc", SettingsPage.Lyrics, "Curved lyrics", "The lines bend around a drum",
        listOf("arc", "curve", "3d", "perspective", "wheel"), section = "Look",
    )
    val LyricsOutputTiming = add(
        "lyrics_output_timing", SettingsPage.Lyrics, "Lyrics timing on this output", "Words earlier or later on this speaker or headphones",
        listOf("sync", "delay", "latency", "bluetooth", "earbuds", "offset", "late", "early", "behind", "синхронизация", "задержка"),
        section = "Timing", sectionKey = "lyrics.timing_section",
    )

    // Scrobbling
    val ListenBrainz = add(
        "listenbrainz", SettingsPage.Scrobbling, "ListenBrainz", "Add the songs you play to your profile",
        listOf("scrobble", "history", "stats", "profile", "token"),
    )
    val ListenServer = add(
        "listen_server", SettingsPage.Scrobbling, "Plays go to", "ListenBrainz, or a Koito or Maloja server of your own",
        listOf("scrobble", "server address", "self-hosted", "own server", "listenbrainz", "api key"),
    )
    val SendPlays = add(
        "send_plays", SettingsPage.Scrobbling, "Send plays of", "All songs, or only songs on this phone",
        listOf("phone only", "all songs", "counted twice"),
    )
    val NowPlaying = add(
        "now_playing", SettingsPage.Scrobbling, "Show what I'm playing now", "Your profile shows the song while it plays",
        listOf("now playing", "profile", "status"),
    )
    val ScrobblingDisconnect = add(
        "scrobbling_disconnect", SettingsPage.Scrobbling, "Disconnect", "Stop sending plays and forget the token",
        listOf("sign out", "remove", "listenbrainz"),
    )

    // Backup and restore
    val SaveBackup = add(
        "save_backup", SettingsPage.Backup, "Save a backup", "Your settings, playlists, likes and favorites in a file",
        listOf("export", "file", "save settings"),
    )
    val RestoreBackup = add(
        "restore_backup", SettingsPage.Backup, "Restore from a backup", "Put them back from a file",
        listOf("import", "file", "new phone"),
    )

    // About
    val Version = add(
        "version", SettingsPage.About, "Version", "Which Octo this is",
        listOf("about", "build", "update", "версия"), titleKey = "about.version",
    )
    val WhatsNew = add(
        "whats_new", SettingsPage.About, "What's new", "The latest additions, in plain words",
        listOf("changes", "changelog", "release notes", "updates", "что нового"), titleKey = "about.whats_new",
    )
    val CheckUpdates = add(
        "check_updates", SettingsPage.About, "Check for updates automatically", "Looks for a new version of Octo every few hours",
        listOf("update", "new version", "upgrade", "auto update", "обновления"),
        section = "Updates", titleKey = "about.check_updates", sectionKey = "about.updates",
    )
    val InstallUpdates = add(
        "install_updates", SettingsPage.About, "Install updates", "Ask me, or when I leave Octo",
        listOf("update", "install", "automatic", "upgrade", "обновления"),
        section = "Updates", titleKey = "about.install_updates", sectionKey = "about.updates",
    )
    val EarlyVersions = add(
        "early_versions", SettingsPage.About, "Try early versions", "New versions before they're finished",
        listOf("beta", "pre-release", "prerelease", "preview", "update", "бета"),
        section = "Updates", titleKey = "about.early_versions", sectionKey = "about.updates",
    )
    val CheckNow = add(
        "check_now", SettingsPage.About, "Check now", "Look for a new version of Octo",
        listOf("update", "new version", "upgrade", "проверить"),
        section = "Updates", titleKey = "about.check_now", sectionKey = "about.updates",
    )
    val BugDetails = add(
        BugDetailsWords.SEARCH_ID, SettingsPage.About, BugDetailsWords.ROW_TITLE, BugDetailsWords.SEARCH_HELPER,
        BugDetailsWords.KEYWORDS, section = BugDetailsWords.GROUP,
        titleKey = "about.bug_report", sectionKey = "about.help",
    )

    // The Crash reports row is always searchable; the switch only when the
    // server in use takes reports (see searchable).
    val CrashReports = add(
        CrashReportsWords.ROW_ID, SettingsPage.About, CrashReportsWords.ROW_TITLE, CrashReportsWords.ROW_SUMMARY,
        CrashReportsWords.ROW_KEYWORDS, section = BugDetailsWords.GROUP,
        titleKey = "about.crash_reports", sectionKey = "about.help",
    )
    val SendCrashReports = add(
        CrashReportsWords.SWITCH_ID, SettingsPage.About, CrashReportsWords.SWITCH_TITLE, CrashReportsWords.SWITCH_SUMMARY,
        CrashReportsWords.SWITCH_KEYWORDS, section = BugDetailsWords.GROUP,
        titleKey = "about.send_crashes", sectionKey = "about.help",
    )
    val OctoLicense = add(
        "octo_license", SettingsPage.About, "Octo license", "PolyForm Noncommercial 1.0.0 and trademark notice",
        listOf("license", "polyform", "noncommercial", "trademark", "legal", "terms", "лицензия"),
        section = "Licenses", titleKey = "about.octo_license", summaryKey = "about.octo_license_summary", sectionKey = "about.licenses",
    )

    val all: List<SettingEntry> get() = registered

    // Settings that belong only to Octo's own glass/accent themes and are hidden
    // on Appearance while Material You is active.
    internal val octoOnlyAppearance: Set<SettingEntry> by lazy {
        setOf(
            MatchSystem,
            AccentColor,
            GlassTint,
            Ambient,
            AmbientHome,
            AmbientLibrary,
            AmbientSearch,
            AmbientSettings,
            AmbientBar,
            AmbientPageArtwork,
        )
    }

    // Settings that belong only to Material You and are hidden while an Octo
    // theme is active.
    internal val materialOnlyAppearance: Set<SettingEntry> by lazy {
        setOf(
            MaterialColor,
            MaterialCustomColor,
        )
    }

    // What search may find: everything, minus the crash switch when the server
    // does not take reports, minus Octo-only appearance rows while Material
    // You is active (and vice versa), and minus Language while the apps offer no choice.
    fun searchable(octoServer: Boolean, material: Boolean = false): List<SettingEntry> =
        registered.filter {
            (octoServer || it !== SendCrashReports) &&
                (!material || it !in octoOnlyAppearance) &&
                (material || it !in materialOnlyAppearance) &&
                (LANGUAGE_CHOICE_OFFERED || it !== Language)
        }

    fun byId(id: String): SettingEntry? = registered.firstOrNull { it.id == id }
}

// The settings that match what was typed, best first: a title that begins
// with it, then titles holding every word, then titles with other words,
// then the line about it. Every typed word must be found somewhere. Ties
// keep the order the settings are written in.
fun searchSettings(query: String, entries: List<SettingEntry> = SettingsIndex.all): List<SettingEntry> = rankSettings(
    query,
    entries,
    title = { it.title },
    other = { (it.keywords + it.page.title + listOfNotNull(it.section)).joinToString(" ") },
    summary = { it.summary },
)
