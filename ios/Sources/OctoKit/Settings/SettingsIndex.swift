import Foundation
import OctoWords

/// The pages Settings opens, in the order the front page lists them.
public enum SettingsPage: String, CaseIterable, Sendable, Hashable, Codable {
    case playback = "Playback"
    case sound = "Sound"
    case radio = "Radio"
    case appearance = "Appearance"
    case library = "Library"
    case server = "Server"
    case streaming = "Streaming"
    case audioQuality = "AudioQuality"
    case lyrics = "Lyrics"
    case scrobbling = "Scrobbling"
    case backup = "Backup"
    case about = "About"

    public var title: String {
        switch self {
        case .playback: OctoStrings.t("settings.page.playback")
        case .sound: OctoStrings.t("settings.page.sound")
        case .radio: OctoStrings.t("settings.page.radio")
        case .appearance: OctoStrings.t("settings.page.appearance")
        case .library: OctoStrings.t("settings.page.library")
        case .server: OctoStrings.t("settings.page.server")
        case .streaming: OctoStrings.t("settings.page.streaming")
        case .audioQuality: OctoStrings.t("settings.page.audio_quality")
        case .lyrics: OctoStrings.t("settings.page.lyrics")
        case .scrobbling: OctoStrings.t("settings.page.scrobbling")
        case .backup: OctoStrings.t("settings.page.backup")
        case .about: OctoStrings.t("settings.page.about")
        }
    }
}

/// One setting as search finds it: the page it is on, the part of the page when there is one,
/// its title, a line about it, and other words people might look for it by. The id marks its
/// row, so search can point at it.
public struct SettingEntry: Sendable, Hashable, Identifiable {
    public let id: String
    public let page: SettingsPage
    private let rawTitle: String
    private let rawSummary: String
    public let keywords: [String]
    private let rawSection: String?
    private let titleKey: String?
    private let summaryKey: String?
    private let sectionKey: String?

    public var title: String { titleKey.map { OctoStrings.t($0) } ?? rawTitle }
    public var summary: String { summaryKey.map { OctoStrings.t($0) } ?? rawSummary }
    public var section: String? { sectionKey.map { OctoStrings.t($0) } ?? rawSection }

    public init(_ id: String, _ page: SettingsPage, _ title: String, _ summary: String = "", _ keywords: [String] = [],
                section: String? = nil, titleKey: String? = nil, summaryKey: String? = nil, sectionKey: String? = nil) {
        self.id = id
        self.page = page
        self.rawTitle = title
        self.rawSummary = summary
        self.keywords = keywords
        self.rawSection = section
        self.titleKey = titleKey
        self.summaryKey = summaryKey
        self.sectionKey = sectionKey
    }

    /// Where it lives, for a search result: "Appearance · Where it shows".
    public var place: String { [page.title, section].compactMap { $0 }.joined(separator: " · ") }
}

/// Every setting, written down once. The rows take their titles from here, so what search finds
/// is always what the page shows. The order breaks ties between equally good matches.
public enum SettingsIndex {
    // Playback. Between songs keeps the id the Crossfade switch had, and the rows under it keep
    // theirs.
    public static let betweenSongs = SettingEntry("crossfade", .playback, "Between songs", "Gapless, Crossfade or Automix",
                                                  ["crossfade", "gapless", "automix", "blend", "mix", "transition", "dj", "smart transitions",
                                                   "between songs", "fade", "кроссфейд", "автомикс", "без пауз", "между треками"],
                                                  titleKey: "between_songs.title", summaryKey: "between_songs.summary")
    public static let crossfadeLength = SettingEntry("crossfade_length", .playback, "Length", "How many seconds a crossfade lasts",
                                                     ["fade", "seconds", "duration", "crossfade length", "longest blend", "длительность"],
                                                     titleKey: "settings.crossfade_length")
    public static let crossfadeCurve = SettingEntry("crossfade_curve", .playback, "Crossfade curve", "How the two volumes cross in a blend",
                                                    ["curve", "fade", "linear", "s-curve", "equal power", "logarithmic", "loudness", "dj", "overlap", "кривая"],
                                                    titleKey: "settings.crossfade_curve")
    public static let filterSweeps = SettingEntry("filter_sweeps", .playback, "Filter sweeps", "Songs thin out as they cross",
                                                  ["filter", "sweep", "bass", "eq", "dj", "фильтры"], titleKey: "settings.filter_sweeps")
    public static let matchTempo = SettingEntry("match_tempo", .playback, "Match tempo", "The next song nudges its speed to the beat",
                                                ["tempo", "bpm", "beat", "beatmatch", "speed", "темп"], titleKey: "settings.match_tempo")
    public static let speed = SettingEntry("speed", .playback, "Speed", "How fast music plays, and its pitch",
                                           ["tempo", "pitch", "faster", "slower", "rate", "semitones", "скорость"], titleKey: "settings.speed")
    public static let skipSilence = SettingEntry("skip_silence", .playback, "Skip silence", "Quiet stretches inside songs are skipped",
                                                 ["quiet", "gaps", "silent", "тишина"], titleKey: "settings.skip_silence")
    public static let songSwipe = SettingEntry("swipe_action", .playback, "Swipe right", "Play it next or add it to the end of the queue",
                                               ["swipe", "gesture", "play next", "add to queue", "queue", "row", "song", "свайп"],
                                               section: "Queue", titleKey: "settings.swipe_right", sectionKey: "settings.queue")
    public static let autoplay = SettingEntry("autoplay", .playback, "Autoplay", "Similar songs keep playing when the queue ends",
                                              ["similar", "continue", "endless", "radio", "queue", "автовоспроизведение"],
                                              section: "Queue", titleKey: "settings.autoplay", summaryKey: "settings.autoplay_summary", sectionKey: "settings.queue")
    public static let resumeWired = SettingEntry("resume_wired", .playback, "Resume when headphones connect", "Plays again when a cable goes back in",
                                                 ["headphones", "cable", "wired", "usb", "plug", "наушники"],
                                                 section: "Headphones", titleKey: "settings.resume_wired", sectionKey: "settings.headphones")
    public static let resumeBluetooth = SettingEntry("resume_bluetooth", .playback, "Resume when Bluetooth connects", "Plays again when Bluetooth reconnects",
                                                     ["bluetooth", "speaker", "car", "headphones", "блютуз"],
                                                     section: "Headphones", titleKey: "settings.resume_bluetooth", sectionKey: "settings.headphones")
    public static let resumeWindow = SettingEntry("resume_window", .playback, "Resume window",
                                                  "How long after disconnecting music still resumes, or resume anyway",
                                                  ["headphones", "earbuds", "airpods", "bluetooth", "connect", "always", "always play",
                                                   "resume anyway", "window", "minutes", "5 minutes", "10 minutes", "30 minutes", "1 hour",
                                                   "наушники", "блютуз", "всегда", "все равно", "всё равно", "все равно продолжать",
                                                   "минут", "час", "1 час", "окно", "возобновление"],
                                                  section: "Headphones", titleKey: "settings.resume_window",
                                                  summaryKey: "settings.resume_window_summary", sectionKey: "settings.headphones")
    public static let castKeepPlaying = SettingEntry("cast_keep_playing", .playback, "Keep playing on the phone when casting ends", "Otherwise the music pauses",
                                                     ["cast", "casting", "airplay", "chromecast", "tv", "speaker", "disconnect", "resume", "phone", "трансляция"],
                                                     section: "Casting", titleKey: "settings.cast_keep_playing", sectionKey: "settings.casting")
    public static let siriShortcuts = SettingEntry("siri_shortcuts", .playback, "Siri and Shortcuts", "What to say to Siri, and every Octo action in Shortcuts",
                                                   ["siri", "shortcuts", "voice", "hey siri", "say", "automation", "app shortcuts",
                                                    "сири", "быстрые команды", "голос", "команды"],
                                                   section: "Siri", titleKey: "siri.settings_title", summaryKey: "siri.settings_summary",
                                                   sectionKey: "siri.settings_group")
    public static let remoteControl = SettingEntry("connect_enabled", .playback, "Remote control",
                                                   "Control playback across your devices signed into this server.",
                                                   ["remote", "remote control", "connect", "octo connect", "devices", "other devices", "control", "пульт",
                                                    "устройства", "управление"],
                                                   section: "Devices", titleKey: "connect.setting_title", summaryKey: "connect.setting_note",
                                                   sectionKey: "connect.setting_group")
    public static let remotePauseElsewhere = SettingEntry("connect_pause_elsewhere", .playback, "Play separately",
                                                          "Play here without pausing other devices or being paused by them.",
                                                          ["play separately", "separate", "independent", "pause", "another device", "other device",
                                                           "elsewhere", "single", "one device", "stop here", "remote", "devices", "connect",
                                                           "отдельно", "пауза", "устройство"],
                                                          section: "Devices", titleKey: "connect.play_separately",
                                                          summaryKey: "connect.play_separately_note", sectionKey: "connect.setting_group")
    public static let connectDeviceName = SettingEntry("connect_device_name", .playback, "Device name",
                                                       "How this iPhone shows on your other devices.",
                                                       ["device name", "name", "rename", "devices", "remote", "connect", "имя", "название"],
                                                       section: "Devices", titleKey: "connect.setting_name",
                                                       summaryKey: "connect.setting_name_note_iphone", sectionKey: "connect.setting_group")

    // Radio: Octo's song radio, made from your music, and live radio, the stations on the air
    public static let radioDiscovery = SettingEntry("radio_discovery", .radio, "Discovery", "How much of a song radio comes from outside your library",
                                                    ["radio", "song radio", "start radio", "autoplay", "new music", "outside", "library only", "discover"],
                                                    section: RadioWords.songRadio)
    public static let radioAdventure = SettingEntry("radio_adventure", .radio, "Adventure", "How far a song radio strays from the song it started from",
                                                    ["radio", "song radio", "start radio", "autoplay", "focused", "wander", "deep cuts", "similar"],
                                                    section: RadioWords.songRadio)
    public static let radioVariety = SettingEntry("radio_variety", .radio, "Artist variety", "How soon an artist or album comes back",
                                                  ["radio", "song radio", "autoplay", "repeat", "spacing", "artist", "album"], section: RadioWords.songRadio)
    public static let radioFavorites = SettingEntry("radio_favorites", .radio, "Favorites more often", "Hearted and 4 or 5 star songs come around more",
                                                    ["radio", "song radio", "autoplay", "favorite", "hearted", "rating", "stars"], section: RadioWords.songRadio)
    public static let liveRadioNear = SettingEntry("live_radio_near", .radio, "Find stations near you",
                                                   "Live stations on the air around a place, to play or keep",
                                                   ["live radio", "radio", "stations", "fm", "am", "local", "near me", "nearby", "internet radio",
                                                    "location", "place", "kept"],
                                                   section: RadioWords.liveRadio)
    public static let radioStations = SettingEntry("radio_stations", .radio, "Stations on your server",
                                                   "The live stations your server keeps, for everyone on it",
                                                   ["live radio", "radio", "radio stations", "internet radio", "streams", "add a station", "server"],
                                                   section: RadioWords.liveRadio)

    // Sound, which has a page of its own
    public static let sound: [SettingEntry] = SoundSearchEntry.all.map {
        let key: String? = switch $0.id {
        case "sound_per_output": "sound.per_output"
        case "sound_equalizer": "sound.equalizer"
        case "sound_loudness": "sound.loudness"
        case "sound_balance": "sound.balance"
        case "sound_correction": "sound.correction"
        case "sound_crossfeed": "sound.crossfeed"
        default: nil
        }
        let extraRu: [String] = switch $0.id {
        case "sound_equalizer": ["звук", "эквалайзер", "бас"]
        case "sound_loudness": ["звук", "громкость"]
        case "sound_balance": ["звук", "баланс"]
        case "sound_crossfeed": ["звук", "кроссфид"]
        case "sound_correction": ["звук", "коррекция"]
        default: ["звук"]
        }
        return SettingEntry($0.id, .sound, $0.title, $0.summary, $0.keywords + extraRu, titleKey: key)
    }

    // Appearance
    public static let theme = SettingEntry("theme", .appearance, "Theme", "The colors of every page, card, menu and control",
                                           ["theme", "light mode", "dark mode", "night", "day", "colors", "palette", "appearance",
                                            "тема", "оформление", "светлая", "темная", "цвета"],
                                           section: "Theme", titleKey: "settings.theme", summaryKey: "settings.theme_summary", sectionKey: "settings.theme")
    public static let themeMatch = SettingEntry("theme_match", .appearance, "Match the system",
                                                "A light theme while the phone is light, a dark one while it is dark",
                                                ["match", "system", "automatic", "day", "night", "как в системе", "авто"],
                                                section: "Theme", titleKey: "settings.match_system", summaryKey: "settings.match_system_summary", sectionKey: "settings.theme")
    public static let language = SettingEntry("language", .appearance, "Language", "The language of every screen, menu and setting",
                                              ["language", "russian", "locale", "translation", "язык", "русский", "перевод"],
                                              section: "Language", titleKey: "lang.row_title", summaryKey: "lang.summary", sectionKey: "lang.title")
    public static let ambient = SettingEntry("ambient", .appearance, "Ambient color from the artwork", "The artwork's colors glowing behind the pages",
                                             ["glow", "background", "colours", "colors", "theme", "strength", "подсветка", "фон"],
                                             titleKey: "settings.ambient", summaryKey: "settings.ambient_summary")
    public static let ambientHome = SettingEntry("ambient_home", .appearance, "Home", "The glow on the home page", ["glow", "главная"],
                                                 section: "Where it shows", titleKey: "settings.ambient_home", sectionKey: "settings.ambient_where")
    public static let ambientLibrary = SettingEntry("ambient_library", .appearance, "Library", "The glow on library lists and pages", ["glow", "медиатека"],
                                                    section: "Where it shows", titleKey: "settings.ambient_library", sectionKey: "settings.ambient_where")
    public static let ambientSearch = SettingEntry("ambient_search", .appearance, "Search", "The glow on the search page", ["glow", "поиск"],
                                                   section: "Where it shows", titleKey: "settings.ambient_search", sectionKey: "settings.ambient_where")
    public static let ambientSettings = SettingEntry("ambient_settings", .appearance, "Settings", "The glow on these pages", ["glow", "настройки"],
                                                     section: "Where it shows", titleKey: "settings.ambient_settings", sectionKey: "settings.ambient_where")
    public static let ambientBar = SettingEntry("ambient_bar", .appearance, "Mini player and bar", "A trace of the song's color in the bar",
                                                ["glow", "bar", "tint", "мини-плеер", "панель"],
                                                section: "Where it shows", titleKey: "settings.ambient_bar", sectionKey: "settings.ambient_where")
    public static let ambientPageArtwork = SettingEntry("ambient_page_artwork", .appearance, "Album and artist pages use their own artwork",
                                                        "The glow follows the album or artist on the page", ["glow", "album", "artist", "cover", "обложка"],
                                                        section: "Where it shows", titleKey: "settings.ambient_page_artwork", sectionKey: "settings.ambient_where")
    public static let homeSections = SettingEntry("home_sections", .appearance, "Home sections", "The order of Home's shelves, and which ones show",
                                                  ["home", "shelves", "sections", "order", "rearrange", "reorder", "move", "hide", "show", "layout",
                                                   "customize", "edit home", "главная", "разделы"],
                                                  section: "Home", titleKey: "home.sections_title", sectionKey: "nav.home")
    public static let playerBackground = SettingEntry("immersive_background", .appearance, "Player background", "What fills the player behind the lyrics",
                                                      ["immersive", "wash", "artwork", "cover", "colour", "color", "blur", "classic", "mesh", "фон плеера"],
                                                      section: "Player", titleKey: "settings.player_background", sectionKey: "settings.full_player")
    public static let animatedArt = SettingEntry(AnimatedArtSetting.prefKey, .appearance, AnimatedArtSetting.title,
                                                 "Apple Music's animated album covers, on the player and album pages",
                                                 ["animated", "album art", "cover", "video", "loop", "apple music", "full screen", "canvas", "анимация обложек"],
                                                 section: "Player", titleKey: "animated_art.title", sectionKey: "settings.full_player")
    public static let liveBackground = SettingEntry("live_background", .appearance, "Live background", "The player's background drifting slowly",
                                                    ["player", "animated", "moving", "motion", "colours", "blur", "живой фон"],
                                                    section: "Player", titleKey: "settings.background_live", sectionKey: "settings.full_player")
    public static let backgroundBrightnessCap = SettingEntry("immersive_bg_brightness_cap", .appearance, "Brightness cap",
                                                             "How bright the background may get, so words stay readable",
                                                             ["background", "dim", "white", "readable", "яркость"],
                                                             section: "Player", titleKey: "settings.background_brightness", sectionKey: "settings.full_player")
    public static let backgroundSaturation = SettingEntry("immersive_bg_saturation", .appearance, "Saturation", "How vivid the background's colors are",
                                                          ["background", "vivid", "colours", "color", "насыщенность"],
                                                          section: "Player", titleKey: "settings.background_saturation", sectionKey: "settings.full_player")
    public static let backgroundContrast = SettingEntry("immersive_bg_contrast", .appearance, "Contrast",
                                                        "How far the background's light and dark parts are pushed apart", ["background", "контраст"],
                                                        section: "Player", titleKey: "settings.background_contrast", sectionKey: "settings.full_player")
    public static let backgroundUseBpm = SettingEntry("immersive_bg_use_bpm", .appearance, "Move with the beat", "The background drifts at the song's pace",
                                                      ["bpm", "beats", "background", "motion", "ритм"],
                                                      section: "Player", titleKey: "settings.background_use_bpm", sectionKey: "settings.full_player")
    public static let backgroundSpeed = SettingEntry("immersive_bg_speed", .appearance, "Drift speed", "How fast the background moves",
                                                     ["background", "slow", "fast", "motion", "speed", "ambience", "скорость"],
                                                     section: "Player", titleKey: "settings.background_speed", sectionKey: "settings.full_player")
    public static let backgroundFps = SettingEntry("immersive_bg_fps", .appearance, "Frame rate", "How smoothly the background moves",
                                                   ["fps", "battery", "smooth", "background", "частота кадров"],
                                                   section: "Player", titleKey: "settings.background_fps", sectionKey: "settings.full_player")
    public static let playlistCovers = SettingEntry("playlist_covers", .appearance, PlaylistCoverStyle.settingName,
                                                    "Designed covers, or the covers of their albums",
                                                    ["playlist", "cover", "artwork", "mosaic", "picture", "designed", "обложки плейлистов"],
                                                    section: "Playlists", titleKey: "covers.setting", sectionKey: "nav.playlists")
    public static let accentColor = SettingEntry("accent_color", .appearance, "Accent color", "The color of selections, sliders, switches and buttons",
                                                 ["accent", "color", "colour", "tint", "highlight", "album art", "cover", "personalize", "акцент", "цвет"],
                                                 section: "Accent color", titleKey: "settings.accent_color", summaryKey: "settings.accent_color_summary", sectionKey: "settings.accent_color")
    public static let glassTint = SettingEntry("accent_glass", .appearance, "Color the glass", "The bar, glass buttons and toasts take the accent too",
                                               ["glass", "glaze", "frosted", "bar", "tint", "accent", "color", "colour", "theme", "стекло"],
                                               section: "Accent color", titleKey: "settings.glass_tint", summaryKey: "settings.glass_tint_summary", sectionKey: "settings.accent_color")
    public static let reduceMotion = SettingEntry("reduce_motion", .appearance, "Reduce motion", "What moves only for show holds still",
                                                  ["animation", "animations", "accessibility", "still", "calm", "motion sickness", "анимация"],
                                                  section: "Motion", titleKey: "settings.reduce_motion", sectionKey: "settings.motion")

    // Library
    public static let phoneAccess = SettingEntry("phone_access", .library, "Music access", "Whether Octo may read the music on this phone",
                                                 ["permission", "allow", "storage", "files"], section: "Music on this phone")
    public static let phoneSongs = SettingEntry("phone_songs", .library, "Songs", "How many songs are on this phone", ["count", "library"],
                                                section: "Music on this phone")
    public static let rescan = SettingEntry("rescan", .library, "Rescan", "Look for new music on this phone",
                                            ["scan", "refresh", "find", "update", "new music"], section: "Music on this phone")
    public static let libraryOnly = SettingEntry("library_only", .library, LibraryOnlyWords.setting,
                                                 "Leave songs found online out of albums, search, artists and radio",
                                                 ["outside", "online", "found", "hide", "only", "my songs", "not in library", "discover", "медиатека", "из сети"],
                                                 section: "Songs found online", titleKey: "settings.library_only", sectionKey: "settings.songs_found_online")
    public static let musicFolders = SettingEntry("music_folders", .library, "Music folders", "Leave a folder's music out of your library",
                                                  ["folders", "exclude", "hide", "include", "podcasts", "recordings", "папки"],
                                                  titleKey: "settings.music_folders")

    // Server and sync
    public static let connectServer = SettingEntry("connect_server", .server, "Connect a server", "Add the music on your own server",
                                                   ["sign in", "login", "add server", "account", "сервер", "войти"],
                                                   titleKey: "server.connect")
    public static let yourServers = SettingEntry("your_servers", .server, "Your servers", "The servers kept on this phone, and the one in use",
                                                 ["servers", "switch server", "several servers", "accounts", "sign out", "remove server", "in use", "серверы"],
                                                 section: "Your servers", titleKey: "server.your_servers", sectionKey: "server.your_servers")
    public static let addServer = SettingEntry("add_server", .server, "Add a server", "Keep another server here and switch to it in one tap",
                                               ["add server", "another server", "second server", "new server", "account", "добавить сервер"],
                                               section: "Your servers", titleKey: "server.add", sectionKey: "server.your_servers")
    public static let serverAddress = SettingEntry("server_address", .server, "Address", "Where the server is", ["server", "url", "host"],
                                                   section: "Connection")
    public static let serverConnection = SettingEntry("server_connection", .server, "Connection", "Whether you are connected at home or away",
                                                      ["home", "away", "network", "local"], section: "Connection")
    public static let serverUser = SettingEntry("server_user", .server, "User", "Who is signed in", ["account", "username", "login"], section: "Connection")
    public static let serverMusicFolder = SettingEntry("server_music_folder", .server, "Music folder", "Limit the library to one of the server's folders",
                                                       ["server folder", "library folder", "limit"], section: "Connection")
    public static let editConnection = SettingEntry("edit_connection", .server, "Edit connection", "Change the address or sign-in",
                                                    ["change server", "password", "address", "sign in"], section: "Connection")
    public static let changePassword = SettingEntry("change_password", .server, "Change password", "Set a new password for your account on the server",
                                                    ["password", "account", "security", "sign in"], section: "Connection")
    public static let serverKind = SettingEntry("server_kind", .server, "Server", "What the server is, and what it offers",
                                                ["version", "navidrome", "octo", "subsonic", "about"], section: "Server")
    public static let serverAnswer = SettingEntry("server_answer", .server, "Response time", "How quickly the server answers",
                                                  ["speed", "ping", "latency", "slow"], section: "Server")
    public static let serverScan = SettingEntry("server_scan", .server, "Its folders", "When the server last looked for new music",
                                                ["scan", "last scan", "new music"], section: "Server")
    public static let octoAdmin = SettingEntry("octo_admin", .server, "Octo admin", "What Octo is doing: services, stations and downloads",
                                               ["admin", "health", "services", "stations"], section: "Connection")
    public static let importMusic = SettingEntry("import", .server, "Bring your music",
                                                 "Your music from another service, a file or a list, and keeping copies of what is missing",
                                                 ["import", "bring your music", "bring my music", "get my music", "move", "transfer", "spotify",
                                                  "apple music", "youtube music", "amazon music", "tidal", "deezer", "qobuz", "soundcloud", "pandora",
                                                  "youtube", "yandex", "yandex music", "tunemymusic", "playlists", "liked", "file", "csv", "paste",
                                                  "missing", "download", "keep copies", "перенос музыки", "перенести музыку", "импорт"],
                                                 section: "Connection", titleKey: "action.import", summaryKey: "imports.settings_summary")
    public static let family = SettingEntry("family", .server, "Family", "Your plan, requests and devices, and the family's",
                                            ["family", "members", "requests", "devices", "approve", "plan", "storage"], section: "Connection")
    public static let signInElsewhere = SettingEntry("sign_in_elsewhere", .server, "Sign in on another device",
                                                     "A QR code your phone or computer scans to sign in with your login",
                                                     ["qr", "scan", "another device", "phone", "computer", "sign in", "login"], section: "Connection")
    public static let lastSynced = SettingEntry("last_synced", .server, "Last synced", "When the server's library was last copied", ["sync", "updated"],
                                                section: "Sync")
    public static let syncNow = SettingEntry("sync_now", .server, "Sync now", "Copy the server's library again", ["sync", "refresh", "update"],
                                             section: "Sync")
    public static let queueSync = SettingEntry("queue_sync", .server, "Sync play queue with the server", "Pick up where another device left off",
                                               ["queue", "resume", "other device", "continue"], section: "Sync")
    public static let reportPlays = SettingEntry("report_plays", .server, "Tell the server what you play",
                                                 "Updates play counts, scrobbles, and automatic download-on-play. Off pauses all three.",
                                                 ["scrobble", "report plays", "play counts", "history", "now playing", "download on play"],
                                                 section: "Sync")
    public static let playlistsToServer = SettingEntry("playlists_to_server", .server, "Save new playlists to the server",
                                                       "Playlists you make here are made there too", ["playlists", "upload", "sync"], section: "Sync")
    public static let shares = SettingEntry("shares", .server, "Shared links", "Links to songs and albums you shared", ["share", "links"],
                                            section: "On the server")
    public static let scanServer = SettingEntry("scan_server", .server, "Scan library now", "Ask the server to look for new music",
                                                ["scan", "refresh", "new music"], section: "On the server")
    public static let listeningNow = SettingEntry("listening_now", .server, "Listening now", "Who else is playing music from the server",
                                                  ["others", "users", "now playing"])
    public static let disconnect = SettingEntry("disconnect", .server, "Sign out", "Sign out of the server in use, which stays in your list",
                                                ["sign out", "log out", "disconnect", "выйти"], titleKey: "server.sign_out")

    // Streaming and downloads, with Audio quality written among them as it always was
    public static let copies = SettingEntry("copies", .streaming, "When a song is on the phone and the server", "Which copy plays",
                                            ["phone copy", "best quality", "duplicate", "prefer"], section: "Streaming")
    public static let accountHome = SettingEntry("account_home", .audioQuality, "At home", "Your account's quality on your home network, for every app",
                                                 ["quality", "bitrate", "family", "home", "account"], section: "Your account")
    public static let accountAway = SettingEntry("account_away", .audioQuality, "Away from home", "Your account's quality anywhere else, for every app",
                                                 ["quality", "bitrate", "family", "away", "data saver", "account"], section: "Your account")
    public static let deviceQuality = SettingEntry("device_quality", .audioQuality, "This phone follows", "Your account's choice, or this app's",
                                                   ["quality", "device", "family", "app"], section: "Quality on this device")
    public static let streamWifi = SettingEntry("stream_wifi", .audioQuality, "Streaming on Wi-Fi", "This app's quality over Wi-Fi",
                                                ["quality", "bitrate", "kbps", "flac", "lossless", "streaming", "wifi", "качество", "битрейт"],
                                                section: "This app", titleKey: "quality.stream_wifi", sectionKey: "settings.this_app")
    public static let startAfter = SettingEntry("start_after", .streaming, StartAfter.settingName, "How much of a song is ready before it starts",
                                                ["buffer", "preload", "start", "slow", "wait", "stutter", "буфер"],
                                                section: "Streaming", titleKey: "quality.start_after")
    public static let streamMobile = SettingEntry("stream_mobile", .audioQuality, "Streaming on mobile data", "This app's quality over mobile data",
                                                  ["quality", "bitrate", "kbps", "flac", "lossless", "cellular", "data saver", "streaming", "mobile", "качество", "мобильная сеть"],
                                                  section: "This app", titleKey: "quality.stream_mobile", sectionKey: "settings.this_app")
    public static let cacheSize = SettingEntry("cache_size", .streaming, "Cache size", "Room for songs played lately, to play without a connection",
                                               ["storage", "offline", "space"], section: "Cache")
    public static let fetchWifi = SettingEntry("fetch_wifi", .streaming, "Fetch ahead on Wi-Fi", "Songs ahead in the queue saved while one plays",
                                               ["prefetch", "preload", "next songs", "offline"], section: "Cache")
    public static let fetchMobile = SettingEntry("fetch_mobile", .streaming, "Fetch ahead on mobile data", "Songs ahead saved on mobile data",
                                                 ["prefetch", "preload", "cellular"], section: "Cache")
    public static let clearCache = SettingEntry("clear_cache", .streaming, "Clear cache", "Free the room the cache takes",
                                                ["free space", "storage", "delete"], section: "Cache")
    public static let downloadQuality = SettingEntry("download_quality", .streaming, "Download quality", "The file downloads come as",
                                                     ["bitrate", "kbps", "flac", "lossless", "offline", "качество загрузки"],
                                                     section: "Downloads", titleKey: "quality.download_quality", sectionKey: "downloads.title")
    public static let downloadFormat = SettingEntry("download_format", .streaming, DownloadFormat.title, DownloadFormat.help,
                                                    ["opus", "aac", "mp3", "flac", "lossless", "format", "codec", "offline", "формат"],
                                                    section: "Downloads", titleKey: "quality.download_format", sectionKey: "downloads.title")
    public static let streamFormat = SettingEntry("stream_format", .audioQuality, DownloadFormat.streamTitle, DownloadFormat.streamHelp,
                                                  ["opus", "aac", "mp3", "flac", "lossless", "format", "codec", "data saver", "формат"],
                                                  section: "This app", titleKey: "quality.stream_format", sectionKey: "settings.this_app")
    public static let wifiOnly = SettingEntry("wifi_only", .streaming, "Download on Wi-Fi only", "Downloads wait for Wi-Fi", ["mobile data", "cellular"],
                                              section: "Downloads")
    public static let keepLiked = SettingEntry("keep_liked", .streaming, "Keep Liked songs downloaded", "Liked songs follow your likes offline",
                                               ["offline", "likes", "auto download"], section: "Downloads")
    public static let streamOnWifi = SettingEntry("stream_on_wifi", .streaming, "Prefer streaming on Wi-Fi", "Stream even when a song is downloaded",
                                                  ["downloaded", "stream"], section: "Downloads")
    public static let downloadedMusic = SettingEntry("downloaded_music", .streaming, "Downloaded music", "What is downloaded, and how much room it takes",
                                                     ["downloads", "offline", "manage"], section: "Downloads")

    // Lyrics
    public static let lyricsOnline = SettingEntry("lyrics_online", .lyrics, "Find lyrics online", "Look lyrics up when your music has none",
                                                  ["internet", "lookup", "lrclib", "synced", "words", "тексты", "текст"],
                                                  titleKey: "lyrics.find_online")
    public static let lyricsScreenOn = SettingEntry("lyrics_screen_on", .lyrics, "Keep the screen on", "While lyrics show in the player",
                                                    ["screen", "timeout", "awake", "display", "экран"],
                                                    titleKey: "lyrics.keep_screen_on")
    public static let lyricsStyle = SettingEntry("lyrics_style", .lyrics, "Lyrics style", "Flowing, or the classic view",
                                                 ["look", "flowing", "classic", "animation", "synced", "karaoke"], section: "Synced lyrics")
    public static let lyricsEmphasis = SettingEntry("lyrics_fx_emphasis", .lyrics, "Emphasis", "How much long notes swell letter by letter",
                                                    ["bloom", "held notes", "letters", "swell"], section: "Look")
    public static let lyricsGlow = SettingEntry("lyrics_fx_glow", .lyrics, "Glow", "How strongly long notes glow", ["shine", "bloom", "light"], section: "Look")
    public static let lyricsLift = SettingEntry("lyrics_fx_lift", .lyrics, "Lift", "How far sung words rise and bob", ["rise", "bob", "bounce"], section: "Look")
    public static let lyricsMotionSpeed = SettingEntry("lyrics_fx_speed", .lyrics, "Motion speed", "How quickly lines move into place",
                                                       ["springs", "faster", "slower", "animation"], section: "Look")
    public static let lyricsInactiveScale = SettingEntry("lyrics_fx_inactive_scale", .lyrics, "Inactive line size", "How big the lines not being sung are",
                                                         ["scale", "size", "smaller", "other lines"], section: "Look")
    public static let lyricsFade = SettingEntry("lyrics_fx_fade", .lyrics, "Fill softness", "How soft the edge of the word fill is",
                                                ["wipe", "gradient", "edge", "soft", "sweep"], section: "Look")
    public static let lyricsCascade = SettingEntry("lyrics_fx_cascade", .lyrics, "Ripple", "How far apart lines start moving",
                                                   ["cascade", "stagger", "wave"], section: "Look")
    public static let lyricsKeepCompleted = SettingEntry("lyrics_keep_completed", .lyrics, "Keep sung lines visible", "Lines already sung stay faintly on screen",
                                                         ["history", "past", "completed", "previous"], section: "Look")
    public static let lyricsArc = SettingEntry("lyrics_arc", .lyrics, "Curved lyrics", "The lines bend around a drum",
                                               ["arc", "curve", "3d", "perspective", "wheel"], section: "Look")
    public static let lyricsBloomFast = SettingEntry("lyrics_bloom_fast", .lyrics, "Bloom fast singing",
                                                     "Notes held out among quick singing bloom too",
                                                     ["bloom", "rap", "fast", "held", "notes", "emphasis", "текст"],
                                                     section: "Look", titleKey: "lyrics.bloom_fast")
    public static let lyricsOutputTiming = SettingEntry("lyrics_output_timing", .lyrics, "Lyrics timing on this output",
                                                        "Words earlier or later on this speaker or headphones",
                                                        ["sync", "delay", "latency", "bluetooth", "earbuds", "offset", "late", "early", "behind", "синхронизация", "задержка"],
                                                        section: "Timing", sectionKey: "lyrics.timing_section")

    // Scrobbling
    public static let listenBrainz = SettingEntry("listenbrainz", .scrobbling, "ListenBrainz", "Add the songs you play to your profile",
                                                  ["scrobble", "history", "stats", "profile", "token"])
    public static let listenServer = SettingEntry("listen_server", .scrobbling, "Plays go to",
                                                  "ListenBrainz, or a Koito or Maloja server of your own",
                                                  ["scrobble", "server address", "self-hosted", "own server", "listenbrainz", "api key"])
    public static let sendPlays = SettingEntry("send_plays", .scrobbling, "Send plays of", "All songs, or only songs on this phone",
                                               ["phone only", "all songs", "counted twice"])
    public static let nowPlaying = SettingEntry("now_playing", .scrobbling, "Show what I'm playing now", "Your profile shows the song while it plays",
                                                ["now playing", "profile", "status"])
    public static let scrobblingDisconnect = SettingEntry("scrobbling_disconnect", .scrobbling, "Disconnect", "Stop sending plays and forget the token",
                                                          ["sign out", "remove", "listenbrainz"])

    // Backup and restore
    public static let saveBackup = SettingEntry("save_backup", .backup, "Save a backup", "Your settings, playlists, likes and favorites in a file",
                                                ["export", "file", "save settings"])
    public static let restoreBackup = SettingEntry("restore_backup", .backup, "Restore from a backup", "Put them back from a file",
                                                   ["import", "file", "new phone"])

    // About
    public static let version = SettingEntry("version", .about, "Version", "Which Octo this is", ["about", "build", "update", "версия"], titleKey: "about.version")
    public static let whatsNew = SettingEntry("whats_new", .about, "What's new", "The latest additions, in plain words",
                                              ["changes", "changelog", "release notes", "updates", "что нового"], titleKey: "about.whats_new")
    public static let checkUpdates = SettingEntry("check_updates", .about, "Check for updates automatically", "Looks for a new version of Octo every few hours",
                                                  ["update", "new version", "upgrade", "auto update", "обновления"],
                                                  section: "Updates", titleKey: "about.check_updates", sectionKey: "about.updates")
    public static let earlyVersions = SettingEntry("early_versions", .about, "Try early versions", "New versions before they're finished",
                                                   ["beta", "pre-release", "prerelease", "preview", "update", "бета"],
                                                   section: "Updates", titleKey: "about.early_versions", sectionKey: "about.updates")
    public static let checkNow = SettingEntry("check_now", .about, "Check now", "Look for a new version of Octo", ["update", "new version", "upgrade", "проверить"],
                                              section: "Updates", titleKey: "about.check_now", sectionKey: "about.updates")
    public static let bugDetails = SettingEntry(BugDetailsWords.searchId, .about, BugDetailsWords.rowTitle, BugDetailsWords.searchHelper,
                                                BugDetailsWords.keywords, section: BugDetailsWords.group,
                                                titleKey: "about.bug_report", sectionKey: "about.help")
    public static let crashSend = SettingEntry(CrashWords.switchSearchId, .about, CrashWords.switchTitle, "Sends crashes and freezes to your Octo server",
                                               CrashWords.keywords, section: BugDetailsWords.group,
                                               titleKey: "about.send_crashes", sectionKey: "about.help")
    public static let crashReports = SettingEntry(CrashWords.rowSearchId, .about, CrashWords.rowTitle, CrashWords.rowHelper, CrashWords.keywords,
                                                  section: BugDetailsWords.group, titleKey: "about.crash_reports", sectionKey: "about.help")
    public static let octoLicense = SettingEntry("octo_license", .about, "Octo license",
                                                 "PolyForm Noncommercial 1.0.0 and trademark notice",
                                                 ["license", "polyform", "noncommercial", "trademark", "legal", "terms", "лицензия"],
                                                 section: "Licenses", titleKey: "about.octo_license", summaryKey: "about.octo_license_summary",
                                                 sectionKey: "about.licenses")

    /// Every setting, in the order written.
    public static let all: [SettingEntry] = [
        betweenSongs, crossfadeLength, crossfadeCurve, filterSweeps, matchTempo, speed, skipSilence, songSwipe, autoplay,
        resumeWired, resumeBluetooth, resumeWindow, castKeepPlaying, remoteControl, remotePauseElsewhere, connectDeviceName, siriShortcuts,
        radioDiscovery, radioAdventure, radioVariety, radioFavorites, liveRadioNear, radioStations,
    ] + sound + [
        theme, themeMatch, language, ambient, ambientHome, ambientLibrary, ambientSearch, ambientSettings, ambientBar, ambientPageArtwork, homeSections,
        playerBackground, animatedArt, liveBackground, backgroundBrightnessCap, backgroundSaturation, backgroundContrast, backgroundUseBpm,
        backgroundSpeed, backgroundFps, playlistCovers, accentColor, glassTint, reduceMotion,
        phoneAccess, phoneSongs, rescan, libraryOnly, musicFolders,
        connectServer, yourServers, addServer, serverAddress, serverConnection, serverUser, serverMusicFolder, editConnection,
        changePassword, serverKind, serverAnswer, serverScan, octoAdmin, importMusic, family, signInElsewhere, lastSynced, syncNow,
        reportPlays, queueSync, playlistsToServer, shares, scanServer, listeningNow, disconnect,
        copies, accountHome, accountAway, deviceQuality, streamWifi, startAfter, streamMobile, cacheSize, fetchWifi, fetchMobile,
        clearCache, downloadQuality, downloadFormat, streamFormat, wifiOnly, keepLiked, streamOnWifi, downloadedMusic,
        lyricsOnline, lyricsScreenOn, lyricsStyle, lyricsEmphasis, lyricsGlow, lyricsLift, lyricsMotionSpeed, lyricsInactiveScale,
        lyricsFade, lyricsCascade, lyricsKeepCompleted, lyricsArc, lyricsBloomFast, lyricsOutputTiming,
        listenBrainz, listenServer, sendPlays, nowPlaying, scrobblingDisconnect,
        saveBackup, restoreBackup,
        version, whatsNew, checkUpdates, earlyVersions, checkNow, bugDetails, crashSend, crashReports, octoLicense,
    ]

    public static func byId(_ id: String) -> SettingEntry? { all.first { $0.id == id } }

    /// The updater's own rows, which a copy that does not update itself never shows.
    public static let updaterRows: Set<String> = [checkUpdates.id, earlyVersions.id, checkNow.id]

    /// What Settings search looks through: every setting, less the updater's rows while the
    /// updater is off, the crash switch while the server in use is not Octo, and Language while
    /// the apps offer no choice.
    public static func searchable(updaterOn: Bool, octoServer: Bool) -> [SettingEntry] {
        all.filter {
            (updaterOn || !updaterRows.contains($0.id)) && (octoServer || $0.id != crashSend.id)
                && (AppLanguage.choiceOffered || $0.id != language.id)
        }
    }
}

/// How well a setting matches, best first: the title begins with what was typed, every word is
/// in the title, the title and other words together cover it, or only the line about it does.
private enum SettingMatch: Int, Comparable {
    case titleStart, title, keywords, summary

    static func < (a: SettingMatch, b: SettingMatch) -> Bool { a.rawValue < b.rawValue }
}

/// Lowercase, accents and punctuation gone, runs of spaces made one, so "wifi" finds "Wi-Fi".
public func settingsNormalized(_ text: String) -> String {
    var kept = String.UnicodeScalarView()
    for scalar in searchKey(text).unicodeScalars {
        switch scalar.properties.generalCategory {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter, .decimalNumber:
            kept.append(scalar)
        default:
            if scalar.properties.isWhitespace { kept.append(" ") }
        }
    }
    return String(kept).split(separator: " ", omittingEmptySubsequences: true).joined(separator: " ")
}

/// A typed word is found in some text when a word there starts with it, or anywhere inside it
/// once it is three letters or more.
private func found(_ word: String, in text: String) -> Bool {
    if text.isEmpty { return false }
    if text.hasPrefix(word) || text.contains(" " + word) { return true }
    return word.count >= 3 && text.contains(word)
}

/// The settings that match what was typed, best first. Every typed word must be found somewhere.
/// Ties keep the order the settings are written in.
public func searchSettings(_ query: String, in entries: [SettingEntry] = SettingsIndex.all) -> [SettingEntry] {
    let typed = settingsNormalized(query)
    if typed.isEmpty { return [] }
    let words = typed.split(separator: " ").map(String.init)
    let matched: [(SettingEntry, SettingMatch)] = entries.compactMap { entry in
        let title = settingsNormalized(entry.title)
        let other = settingsNormalized((entry.keywords + [entry.page.title] + [entry.section].compactMap { $0 }).joined(separator: " "))
        let summary = settingsNormalized(entry.summary)
        let match: SettingMatch
        if title.hasPrefix(typed) {
            match = .titleStart
        } else if words.allSatisfy({ found($0, in: title) }) {
            match = .title
        } else if words.allSatisfy({ found($0, in: title) || found($0, in: other) }) {
            match = .keywords
        } else if words.allSatisfy({ found($0, in: title) || found($0, in: other) || found($0, in: summary) }) {
            match = .summary
        } else {
            return nil
        }
        return (entry, match)
    }
    // A stable sort: equal matches keep the written order.
    return matched.enumerated()
        .sorted { a, b in a.element.1 != b.element.1 ? a.element.1 < b.element.1 : a.offset < b.offset }
        .map(\.element.0)
}
