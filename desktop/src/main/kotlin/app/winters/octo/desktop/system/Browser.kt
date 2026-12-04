package app.winters.octo.desktop.system

import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.currentOs
import java.awt.Desktop
import java.net.URI

// Opens a web address in the person's own browser: Java's way where the
// platform has one, else the platform's own command. Only http and https,
// so nothing else can be launched through it. False when nothing opened.
interface BrowserDesktop {
    fun browse(uri: URI): Boolean
}

object RealBrowserDesktop : BrowserDesktop {
    override fun browse(uri: URI): Boolean {
        val desktop = runCatching { Desktop.getDesktop().takeIf { Desktop.isDesktopSupported() && it.isSupported(Desktop.Action.BROWSE) } }.getOrNull() ?: return false
        return runCatching { desktop.browse(uri) }.isSuccess
    }
}

fun runCommand(command: List<String>): Boolean = runCatching { ProcessBuilder(command).start() }.isSuccess

fun openInBrowser(
    url: String,
    os: DesktopOs = currentOs(),
    desktop: BrowserDesktop = RealBrowserDesktop,
    run: (List<String>) -> Boolean = ::runCommand,
): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    if (uri.scheme != "https" && uri.scheme != "http") return false
    if (desktop.browse(uri)) return true
    val command = when (os) {
        DesktopOs.Windows -> listOf("rundll32", "url.dll,FileProtocolHandler", uri.toString())
        DesktopOs.Mac -> listOf("open", uri.toString())
        DesktopOs.Linux -> listOf("xdg-open", uri.toString())
    }
    return run(command)
}
