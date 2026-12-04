package app.winters.octo.desktop.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private fun root(): File {
    var dir = File("").absoluteFile
    while (!File(dir, "settings.gradle.kts").exists() && !File(dir, "settings.gradle").exists()) dir = dir.parentFile ?: error("no repository root above ${File("").absolutePath}")
    return dir
}

private fun mainSources(): List<File> =
    File(root(), "desktop/src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

class CrashGuardsTest {
    @Test
    fun everyApplicationRootProvidesTheRecorder() {
        val bad = ArrayList<String>()
        for (f in mainSources()) {
            val lines = f.readLines()
            lines.forEachIndexed { i, line ->
                val t = line.trim()
                if ((t.startsWith("application {") || t.startsWith("application(")) && lines.drop(i + 1).take(3).none { "CrashWindowRoot" in it }) bad += "${f.name}:${i + 1}"
            }
        }
        assertEquals(bad.toString(), 0, bad.size)
        assertTrue(mainSources().any { f -> f.readLines().any { it.trim().startsWith("application") } })
    }

    @Test
    fun everyUncaughtHandlerGoesThroughTheRecorder() {
        val bad = ArrayList<String>()
        for (f in mainSources().filter { it.name != "CrashNote.kt" }) {
            val text = f.readText()
            Regex("""set(Default)?UncaughtExceptionHandler\s*[({]([^;]{0,200})""").findAll(text).forEach { m ->
                if ("CrashNote.chain" !in m.groupValues[2]) bad += f.name
            }
        }
        assertEquals(bad.toString(), 0, bad.size)
    }

    @Test
    fun noGitHubTokenOrConnectionExistsAnywhere() {
        val names = setOf("CrashNote", "HsErrScan", "EventWatchdog", "CrashTrigger", "DesktopCrashClients", "DesktopCrashCollector", "DesktopCrashRuntime", "CrashNeedles", "IssueLookup", "CrashReportsPage")
        val words = listOf("GITHUB_TOKEN", "ghp_", "github_pat_", "Authorization", "client_secret", "oauth", "OAuth")
        for (f in mainSources().filter { it.nameWithoutExtension in names }) {
            val text = f.readText()
            for (w in words) assertTrue("${f.name} holds $w", w !in text)
        }
    }
}
