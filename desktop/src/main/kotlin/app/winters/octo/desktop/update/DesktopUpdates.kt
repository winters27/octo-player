package app.winters.octo.desktop.update

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.winters.octo.connection.distrustingTls
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.settings.separateProfile
import app.winters.octo.desktop.system.RunningAppImage
import app.winters.octo.desktop.system.inFlatpak
import app.winters.octo.desktop.system.inUnpackedAppImageFolder
import app.winters.octo.desktop.system.installedProgram
import app.winters.octo.desktop.system.runningAppImage
import app.winters.octo.update.GITHUB_API
import app.winters.octo.update.InstallWhen
import app.winters.octo.update.ManifestAsset
import app.winters.octo.update.PlayerApp
import app.winters.octo.update.PlayerUpdater
import app.winters.octo.update.PlayerVersion
import app.winters.octo.update.ReleaseFeed
import app.winters.octo.update.UpdateCheck
import app.winters.octo.update.UpdateTiming
import app.winters.octo.update.trustedKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

// Whether this Octo looks for updates, and if not, why not. Only an
// installed Octo does: a build run from source, a run with a folder of its
// own, and the portable zip never replace themselves. -Docto.updates.force=true
// turns it on anyway, for trying the updater from a build (with
// -Docto.updates.api=<address> pointing it at a pretend GitHub).
sealed interface UpdaterAvailability {
    data class On(val running: PlayerVersion) : UpdaterAvailability
    data class Off(val why: String) : UpdaterAvailability
}

// The file name the portable zip carries beside the app's jars.
const val PORTABLE_MARK = "octo-portable"

// What the Flatpak copy says in place of the updater.
const val FLATPAK_UPDATES =
    "This is the Flatpak copy, so Flatpak keeps it up to date: use your software center, or flatpak update. " +
        "A copy installed from a .flatpak file updates by installing the next one from Octo's releases page."

// What an AppImage unpacked by hand says in place of the updater.
const val UNPACKED_APPIMAGE_UPDATES =
    "This Octo runs from an AppImage's unpacked files, so it doesn't update itself. Run the AppImage itself and it does."

// What an AppImage in a folder Octo can't write to says.
fun lockedAppImageUpdates(file: File): String =
    "Octo can't replace its AppImage in ${file.absoluteFile.parent}. Keep it in a folder of your own, such as ~/Applications, and it updates itself."

fun updaterAvailability(
    version: String? = System.getProperty("octo.version"),
    installed: Boolean = installedProgram() != null,
    portable: Boolean = runningFolder()?.let { File(it, PORTABLE_MARK).isFile } == true,
    forced: Boolean = System.getProperty(FORCE_PROPERTY) == "true",
    hasKeys: Boolean = trustedKeys().isNotEmpty(),
    flatpak: Boolean = inFlatpak(),
    appImage: RunningAppImage? = runningAppImage(),
    unpackedAppImage: Boolean = inUnpackedAppImageFolder(),
    replaceable: (File) -> Boolean = ::canReplaceAppImage,
): UpdaterAvailability {
    val running = PlayerVersion.parse(version) ?: return UpdaterAvailability.Off("This is a development build, so it doesn't update itself.")
    // A Flatpak can't run an installer, and Flatpak itself keeps it up to date.
    if (flatpak) return UpdaterAvailability.Off(FLATPAK_UPDATES)
    if (!hasKeys) return UpdaterAvailability.Off("This build has no key to check updates with.")
    if (forced) return UpdaterAvailability.On(running)
    if (unpackedAppImage) return UpdaterAvailability.Off(UNPACKED_APPIMAGE_UPDATES)
    // An AppImage updates by replacing its own file (AppImageUpdate.kt).
    if (appImage != null) {
        return if (replaceable(appImage.file)) UpdaterAvailability.On(running) else UpdaterAvailability.Off(lockedAppImageUpdates(appImage.file))
    }
    if (portable) return UpdaterAvailability.Off("This is the portable copy. New versions are on Octo's releases page.")
    if (!installed) return UpdaterAvailability.Off("Only an installed Octo updates itself.")
    return UpdaterAvailability.On(running)
}

const val FORCE_PROPERTY = "octo.updates.force"
const val API_PROPERTY = "octo.updates.api"

// The folder of the jar this runs from.
private fun runningFolder(): File? = runCatching {
    File(DesktopUpdates::class.java.protectionDomain.codeSource.location.toURI()).parentFile
}.getOrNull()

// The kind of package a Linux system installs, from /etc/os-release.
fun linuxPackageKind(osRelease: String?, hasDpkg: Boolean, hasRpm: Boolean): String? {
    val words = osRelease.orEmpty().lineSequence()
        .filter { it.startsWith("ID=") || it.startsWith("ID_LIKE=") }
        .flatMap { it.substringAfter('=').trim('"', '\'', ' ').split(' ') }
        .map { it.lowercase() }
        .toSet()
    return when {
        words.any { it in setOf("arch", "manjaro", "endeavouros", "cachyos", "garuda") } -> PACMAN_KIND
        words.any { it in setOf("debian", "ubuntu") } -> "deb"
        words.any { it in setOf("fedora", "rhel", "centos", "suse", "opensuse") || it.startsWith("opensuse") } -> "rpm"
        hasDpkg -> "deb"
        hasRpm -> "rpm"
        else -> null
    }
}

// The kinds the release's update list gives an Arch Linux package and an
// AppImage.
const val PACMAN_KIND = "pkg.tar.zst"
const val APPIMAGE_KIND = "appimage"

// The chip, as the release names it.
fun archName(arch: String = System.getProperty("os.arch").orEmpty()): String = when (arch.lowercase()) {
    "amd64", "x86_64", "x64" -> "x64"
    "aarch64", "arm64" -> "arm64"
    else -> arch.lowercase()
}

// The chip a Mac really has, as the release names it. An Intel copy of
// Octo runs on Apple silicon through Rosetta, where Java says x86_64 but the
// system still says arm64 (hw.optional.arm64), so the next version is the
// one made for the chip: an Intel copy moves to Apple silicon's DMG.
fun macArch(jvmArch: String = System.getProperty("os.arch").orEmpty(), appleSilicon: () -> Boolean? = ::readAppleSilicon): String {
    val arch = archName(jvmArch)
    return if (arch == "x64" && appleSilicon() == true) "arm64" else arch
}

// Whether this Mac is Apple silicon, or null when the system can't say.
private fun readAppleSilicon(): Boolean? = runCatching {
    val process = ProcessBuilder("sysctl", "-n", "hw.optional.arm64").redirectErrorStream(true).start()
    val said = process.inputStream.bufferedReader().readText().trim()
    if (!process.waitFor(5, TimeUnit.SECONDS)) {
        process.destroy()
        null
    } else {
        // An Intel Mac has no such value and says so.
        said == "1"
    }
}.getOrNull()

// This system's installer among a release's files: the MSI on Windows,
// the DMG on macOS, and on Linux the AppImage, DEB, RPM or pacman package
// (`linuxKind`), for this chip.
fun installerFor(assets: List<ManifestAsset>, os: DesktopOs, arch: String, linuxKind: String?): ManifestAsset? {
    val (system, kind) = when (os) {
        DesktopOs.Windows -> "windows" to "msi"
        DesktopOs.Mac -> "macos" to "dmg"
        DesktopOs.Linux -> "linux" to (linuxKind ?: return null)
    }
    return assets.firstOrNull { it.os == system && it.arch == arch && it.kind == kind }
}

// Where downloads wait, with the installer's log: never inside the
// program's own folder, since a new version empties that folder as it
// goes in, the running installer and its log included. The user's temp
// folder on Windows and macOS; the cache on Linux, whose /tmp every user
// shares, and for a run with a folder of its own. When the first is
// inside the program's folder, the next; when all are, the home folder.
fun updatesFolder(
    cache: File,
    program: File?,
    os: DesktopOs,
    temp: File = File(System.getProperty("java.io.tmpdir")),
    separate: Boolean = separateProfile(),
    home: File = File(System.getProperty("user.home")),
): File {
    val own = File(cache, "updates")
    val choices = listOfNotNull(
        own.takeIf { separate || os == DesktopOs.Linux },
        File(File(temp, "Octo"), "updates").takeIf { os != DesktopOs.Linux },
        own,
    )
    val root = program?.let { programFolder(it, os) } ?: return choices.first()
    return choices.firstOrNull { !isInside(it, root, os) } ?: File(home, ".octo-updates")
}

// The folder a new version replaces as a whole: the program's own on
// Windows, the app bundle on macOS, the package's folder on Linux
// (/opt/octo for /opt/octo/bin/Octo).
fun programFolder(program: File, os: DesktopOs): File {
    val parent = program.absoluteFile.parentFile ?: return program.absoluteFile
    return when (os) {
        DesktopOs.Windows -> parent
        DesktopOs.Mac -> generateSequence(parent) { it.parentFile }.firstOrNull { it.name.endsWith(".app") } ?: parent
        DesktopOs.Linux -> if (parent.name == "bin") parent.parentFile ?: parent else parent
    }
}

// Whether `file` is `folder` or anywhere inside it. Windows ignores case.
fun isInside(file: File, folder: File, os: DesktopOs): Boolean {
    fun key(of: File) = of.absoluteFile.normalize().path.replace('\\', '/').trimEnd('/').let { if (os == DesktopOs.Windows) it.lowercase() else it }
    val inner = key(file)
    val outer = key(folder)
    return inner == outer || inner.startsWith("$outer/")
}

// The desktop's updater: checks shortly after start while "Check for updates
// on startup" is on, and every six hours while "Check for updates
// automatically" is on. As soon as a new signed release is verified, it
// exposes `available` so a glaze popup can show right away while the
// installer downloads in the background into `ready`.
@Stable
class DesktopUpdates(
    private val settings: SettingsStore,
    val availability: UpdaterAvailability,
    private val os: DesktopOs,
    private val folder: File,
    private val updater: PlayerUpdater?,
    // Starts a process; tests hand in their own.
    private val start: (List<String>) -> Process = { ProcessBuilder(it).redirectErrorStream(true).start() },
    private val now: () -> Long = System::currentTimeMillis,
    // The installed program, which Windows opens again after the update.
    private val program: File? = installedProgram()?.let(::File),
    // The AppImage this Octo runs from, which an update replaces, and this
    // process, which the AppImage waits out before it opens again.
    private val appImage: RunningAppImage? = runningAppImage(),
    private val pid: Long = ProcessHandle.current().pid(),
    private val startupDelayMs: Long = UpdateTiming.STARTUP_CHECK_DELAY_MS,
) {
    val enabled: Boolean get() = availability is UpdaterAvailability.On && updater != null

    val runningVersion: PlayerVersion? get() = (availability as? UpdaterAvailability.On)?.running

    // A newer release whose manifest checked out and whose installer is
    // downloading now (or failed to finish downloading).
    var available by mutableStateOf<UpdateCheck.Available?>(null)
        private set

    // How far the current download has got (0..1), or null when idle.
    var downloadProgress by mutableStateOf<Float?>(null)
        private set

    // Why the current update's download stopped, when it failed after being
    // found, so an open popup can show a Try again button.
    var downloadFailed by mutableStateOf<String?>(null)
        private set

    // The update downloaded and checked, waiting to go in.
    var ready by mutableStateOf<UpdateCheck.Ready?>(null)
        private set

    var checking by mutableStateOf(false)
        private set

    // The last check's outcome in a line, and when it ran.
    var lastLine by mutableStateOf<String?>(null)
        private set

    // The release tag whose startup/background check wants to show the glaze
    // popup, cleared once shown or dismissed.
    var promptTag by mutableStateOf<String?>(null)
        private set

    // The release tag whose popup was already shown in this session.
    var promptedTag by mutableStateOf<String?>(null)
        private set

    val foundTag: String? get() = ready?.tag ?: available?.tag

    fun shouldShowPrompt(dismissedTag: String?): Boolean {
        val tag = promptTag ?: return false
        return tag == foundTag && tag != dismissedTag && tag != promptedTag
    }

    fun markPromptShown(tag: String) {
        promptedTag = tag
        if (promptTag == tag) promptTag = null
    }

    // Dismissing with Later keeps this version quiet until a newer release
    // comes out; Settings > About and the Settings dot still keep it ready.
    fun dismissPrompt(tag: String) {
        promptedTag = tag
        if (promptTag == tag) promptTag = null
        if (settings.current.updates.dismissedTag != tag) {
            settings.update { it.copy(updates = it.updates.copy(dismissedTag = tag)) }
        }
    }

    private fun notePromptCandidate(tag: String) {
        if (tag != settings.current.updates.dismissedTag && tag != promptedTag) {
            promptTag = tag
        }
    }

    private var loop: Job? = null
    private var launched = false

    // Checks shortly after start when "Check for updates on startup" is on,
    // then every six hours while "Check for updates automatically" is on; a
    // rate limit from GitHub pushes the next check back to when it said.
    fun start(scope: CoroutineScope) {
        if (!enabled || loop != null) return
        loop = scope.launch {
            if (settings.current.updates.checkOnStartup) {
                delay(startupDelayMs)
                val retryAt = if (settings.current.updates.checkOnStartup) check(prompt = true) else null
                delay(UpdateTiming.nextWait(now(), retryAt))
            } else {
                delay(UpdateTiming.INTERVAL_MS)
            }
            while (isActive) {
                val retryAt = if (settings.current.updates.checkAutomatically) check(prompt = true) else null
                delay(UpdateTiming.nextWait(now(), retryAt))
            }
        }
    }

    // Checks now, surfacing `available` as soon as the signed manifest checks
    // out and then downloading the installer with progress into `ready`.
    // When `prompt` is true (startup and periodic checks), a new non-dismissed
    // release raises `promptTag` so the window opens its glaze popup.
    // Returns when GitHub asked to be left alone until, if it did.
    suspend fun check(prompt: Boolean = false): Long? {
        val updater = updater ?: return null
        if (checking) return null
        checking = true
        downloadFailed = null
        val early = settings.current.updates.earlyVersions
        val result = try {
            coroutineScope {
                val caller = coroutineContext
                withContext(Dispatchers.IO) {
                    updater.check(
                        early,
                        onAvailable = { found ->
                            launch(caller) {
                                if (ready?.tag != found.tag) {
                                    available = found
                                    downloadProgress = 0f
                                    downloadFailed = null
                                }
                                if (prompt) notePromptCandidate(found.tag)
                            }
                        },
                        onProgress = { done, total ->
                            val fraction = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                            launch(caller) { downloadProgress = fraction }
                        },
                    )
                }
            }
        } finally {
            checking = false
            downloadProgress = null
        }
        val at = now()
        when (result) {
            is UpdateCheck.Ready -> {
                ready = result
                available = null
                downloadFailed = null
                lastLine = null
                if (prompt) notePromptCandidate(result.tag)
            }
            is UpdateCheck.UpToDate -> {
                ready = null
                available = null
                downloadFailed = null
                promptTag = null
                withContext(Dispatchers.IO) { forgetDownloads() }
                lastLine = "Octo is up to date."
            }
            is UpdateCheck.Available -> {
                available = result
                downloadFailed = null
                lastLine = "Octo ${result.version} is out."
                if (prompt) notePromptCandidate(result.tag)
            }
            is UpdateCheck.NoInstaller -> {
                available = null
                downloadFailed = null
                promptTag = null
                lastLine = "Octo ${result.version} is out, but not yet for this computer."
            }
            is UpdateCheck.Refused -> {
                ready = null
                available = null
                promptTag = null
                downloadFailed = "An update didn't pass its safety check, so it was deleted."
                lastLine = "An update didn't pass its safety check, so it was deleted. Octo will look again later."
            }
            is UpdateCheck.Unavailable -> {
                if (available != null) {
                    downloadFailed = "Couldn't finish downloading the update. Try again."
                }
                lastLine = "Couldn't check for updates just now. Octo will try again later."
            }
        }
        checkedAt = at
        return (result as? UpdateCheck.Unavailable)?.retryAt
    }

    var checkedAt by mutableStateOf<Long?>(null)
        private set

    // Downloads from releases that are no longer the one to install.
    private fun forgetDownloads() {
        folder.listFiles()?.filter(File::isDirectory)?.forEach { it.deleteRecursively() }
    }

    // Whether Octo puts a ready update in itself, and so can also do it as
    // it quits (Install updates: When I quit): on Windows, and an AppImage.
    val selfInstalls: Boolean get() = os == DesktopOs.Windows || (os == DesktopOs.Linux && appImage != null)

    // What the ready update's button does here: restart into it on Windows
    // and in an AppImage, open the disk image on macOS, show the package on
    // Linux.
    val installAction: String get() = when {
        selfInstalls -> "Restart to update"
        os == DesktopOs.Mac -> "Open installer"
        else -> "Show package"
    }

    // A line on how the ready update goes in, for its row.
    fun installHelp(update: UpdateCheck.Ready): String = when (os) {
        DesktopOs.Windows -> "Octo closes, installs it, and opens again. Your queue and settings stay."
        DesktopOs.Mac -> "Opens the disk image; drag Octo into Applications to replace this one."
        DesktopOs.Linux -> when {
            appImage != null -> "Octo closes, puts the new AppImage in place of this one, and opens again. Your queue and settings stay."
            update.asset.kind == "deb" -> "Install it with your software center, or: sudo apt install ./${update.file.name}"
            update.asset.kind == PACMAN_KIND -> "Install it with: sudo pacman -U ./${update.file.name}"
            else -> "Install it with your software center, or: sudo dnf install ./${update.file.name}"
        }
    }

    // "Restart to update": on Windows, starts the installer's script and,
    // when Windows has it running, quits Octo the usual way (saving the
    // queue, plays and settings) so it can go in. An AppImage puts the new
    // one in place, starts a waiter that opens it once Octo is gone, and
    // quits the same way. On macOS and Linux otherwise, opens the installer
    // or its folder and leaves Octo running. False when nothing could start.
    fun install(quit: () -> Unit): Boolean {
        val update = ready ?: return false
        val image = appImage.takeIf { os == DesktopOs.Linux }
        return when {
            os == DesktopOs.Windows -> {
                if (!launchWindowsInstall(update, relaunch = true)) return false
                quit()
                true
            }
            image != null -> {
                if (!swapAppImage(update, image, relaunch = true)) return false
                quit()
                true
            }
            os == DesktopOs.Mac -> {
                if (!update.file.isFile) {
                    ready = null
                    lastLine = "The downloaded update was cleared away. Octo will fetch it again."
                    return false
                }
                val opened = runCatching { start(listOf("open", update.file.absolutePath)) }.isSuccess
                if (!opened) lastLine = "Couldn't open the installer. It stays ready for the next try."
                opened
            }
            else -> {
                if (!update.file.isFile) {
                    ready = null
                    lastLine = "The downloaded update was cleared away. Octo will fetch it again."
                    return false
                }
                val opened = runCatching { start(listOf("xdg-open", update.file.parentFile.absolutePath)) }.isSuccess
                if (!opened) lastLine = "Couldn't open the package folder. It stays ready for the next try."
                opened
            }
        }
    }

    // As Octo quits: with "Automatically when I quit", a ready update goes
    // in on Windows and in an AppImage, and Octo stays closed afterwards.
    fun onQuit() {
        val update = ready ?: return
        if (!selfInstalls || settings.current.updates.install != InstallWhen.OnQuit) return
        val image = appImage.takeIf { os == DesktopOs.Linux }
        if (image != null) swapAppImage(update, image, relaunch = false) else launchWindowsInstall(update, relaunch = false)
    }

    // The AppImage's update: the new file in place of the old, then, when
    // asked, the waiter that opens it once this Octo has quit. False, with
    // the reason in the row, when the file stayed as it was or the waiter
    // could not start (the new version is in place then, for the next open).
    private fun swapAppImage(update: UpdateCheck.Ready, image: RunningAppImage, relaunch: Boolean): Boolean {
        if (launched) return true
        if (!update.file.isFile) {
            ready = null
            lastLine = "The downloaded update was cleared away. Octo will fetch it again."
            return false
        }
        replaceAppImage(update.file, image.file, update.asset.sha256)?.let { why ->
            lastLine = why
            return false
        }
        launched = true
        if (relaunch && runCatching { start(appImageRelaunch(pid, image.file, image.unpacked)) }.isFailure) {
            ready = null
            lastLine = "Octo ${update.version} is in place. It starts the next time you open Octo."
            return false
        }
        return true
    }

    private fun launchWindowsInstall(update: UpdateCheck.Ready, relaunch: Boolean): Boolean {
        if (launched) return true
        // The temp folder can be emptied while an update waits; the next
        // check fetches it again.
        if (!update.file.isFile) {
            ready = null
            lastLine = "The downloaded update was cleared away. Octo will fetch it again."
            return false
        }
        val command = WindowsInstall.command(update.file, octoProcesses(), File(update.file.parentFile, "install.log"), program, relaunch)
        val started = runCatching {
            val process = start(command)
            process.waitFor(LAUNCH_WAIT_S, TimeUnit.SECONDS) && process.exitValue() == 0
        }.getOrDefault(false)
        if (started) {
            launched = true
        } else {
            lastLine = "The update couldn't start. It stays ready for the next try."
        }
        return started
    }

    companion object {
        private const val LAUNCH_WAIT_S = 30L

        // The updater for this Octo, or one that stays off, with why.
        fun forThisApp(settings: SettingsStore, cache: File, os: DesktopOs): DesktopUpdates {
            val program = installedProgram()?.let(::File)
            val appImage = if (os == DesktopOs.Linux) runningAppImage(program?.path) else null
            val availability = updaterAvailability(installed = program != null, appImage = appImage)
            val folder = updatesFolder(cache, program, os)
            val on = availability as? UpdaterAvailability.On
                ?: return DesktopUpdates(settings, availability, os, folder, null, program = program, appImage = appImage)
            // A client of its own: the system's certificates less the
            // distrusted ones, never a server's trusted ones or its headers.
            val client = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .distrustingTls()
                .build()
            val api = System.getProperty(API_PROPERTY)?.toHttpUrlOrNull() ?: GITHUB_API
            // An AppImage takes the next AppImage, whatever the system installs.
            val linuxKind = when {
                os != DesktopOs.Linux -> null
                appImage != null -> APPIMAGE_KIND
                else -> linuxPackageKind(runCatching { File("/etc/os-release").readText() }.getOrNull(), File("/usr/bin/dpkg").exists(), File("/usr/bin/rpm").exists())
            }
            val arch = if (os == DesktopOs.Mac) macArch() else archName()
            val updater = PlayerUpdater(
                PlayerApp.Desktop,
                on.running,
                ReleaseFeed(client, File(folder, "releases.json"), "Octo/${on.running} (desktop)", apiBase = api),
                client,
                folder,
                trustedKeys(),
                pick = { assets -> installerFor(assets, os, arch, linuxKind) },
            )
            return DesktopUpdates(settings, availability, os, folder, updater, program = program, appImage = appImage)
        }
    }
}
