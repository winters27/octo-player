package app.winters.octo.desktop.system

import app.winters.octo.desktop.settings.PROFILE_VARIABLE
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.awt.GraphicsEnvironment
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LinuxWindowClassTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun aFreshOctoWindowMatchesItsLauncher() {
        assumeTrue(System.getProperty("os.name") == "Linux")
        assumeFalse(GraphicsEnvironment.isHeadless())
        val paths = System.getenv("PATH").orEmpty().split(File.pathSeparator)
        assumeTrue("The X11 window check needs xdotool and xprop", listOf("xdotool", "xprop").all { tool ->
            paths.any { it.isNotEmpty() && File(it, tool).canExecute() }
        })

        // A fresh VM matters: a toolkit opened by an earlier test would keep that test's class.
        val java = File(System.getProperty("java.home"), "bin/java").path
        val profile = folder.newFolder("profile")
        val log = folder.newFile("start.log")
        val octo = ProcessBuilder(
            java, "-Duser.home=${profile.path}", "-Dcompose.application.configure.swing.globals=true",
            "-cp", System.getProperty("java.class.path"),
            "app.winters.octo.desktop.MainKt",
        ).apply {
            environment()[PROFILE_VARIABLE] = profile.path
            redirectErrorStream(true)
            redirectOutput(log)
        }.start()
        try {
            val search = ProcessBuilder(
                "xdotool", "search", "--sync", "--onlyvisible", "--all", "--pid", octo.pid().toString(),
                "--name", "--limit", "1", "^Octo$",
            ).redirectErrorStream(true).start()
            val window = try {
                assertTrue(search.waitFor(30, TimeUnit.SECONDS), "No Octo window:\n${log.readText()}")
                val output = search.inputStream.bufferedReader().use { it.readText().trim() }
                assertEquals(0, search.exitValue(), output)
                output
            } finally {
                if (search.isAlive) search.destroyForcibly()
            }
            val property = commandOutput("xprop", "-id", window, "WM_CLASS").trim()
            val expected = linuxDesktopEntry("/opt/octo/bin/Octo").lineSequence()
                .single { it.startsWith("StartupWMClass=") }.substringAfter('=')
            assertEquals("WM_CLASS(STRING) = \"$expected\", \"$expected\"", property)
        } finally {
            octo.destroyForcibly()
            octo.waitFor(5, TimeUnit.SECONDS)
        }
    }

    private fun commandOutput(vararg args: String): String {
        val process = ProcessBuilder(*args).redirectErrorStream(true).start()
        try {
            assertTrue(process.waitFor(5, TimeUnit.SECONDS), "${args.first()} did not finish")
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertEquals(0, process.exitValue(), output)
            return output
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
