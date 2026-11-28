package app.winters.octo.diagnostics

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The system values a log line may hold.
private val ALLOWED_BUILD = setOf("Build.MANUFACTURER", "Build.MODEL", "Build.VERSION.RELEASE", "Build.VERSION.SDK_INT")

// Where free text comes from: a message, a description, a name or title a
// person gave, an address, another app's or process's name.
private val FREE_TEXT = listOf(
    ".message", "localizedMessage", ".description", "getDescription", ".title", ".label", ".username",
    "serverUrl", "homeUrl", ".host", "displayName", "processName", "packageName", "printStackTrace", "getName(",
)

// Any `.name` but a class name (a file, a thread, an enum value read from
// outside can carry a title or a host).
private val OTHER_NAME = Regex("""(?<!javaClass)\.name\b""")

// A source pin over the diagnostics folder: the files that write memory log
// lines take no free text, the only system values anywhere in the folder
// are the four allowed ones, `playing` never comes from the screen's
// connection, and the log reads no injected object.
class DiagnosticsLineSourceTest {
    private val root = File(System.getProperty("octo.mainSources")!!, "app/winters/octo/diagnostics")

    private val files: List<File> get() = root.listFiles { file -> file.extension == "kt" }!!.sortedBy { it.name }

    private fun code(file: File) = file.readLines().joinToString("\n") { it.substringBefore("//") }

    @Test
    fun theLineWritersAreTheseFiles() {
        assertEquals(listOf("CrashNote.kt", "DiagnosticsLog.kt", "MemoryReader.kt"), files.filter { "HealthLines." in code(it) }.map { it.name })
    }

    @Test
    fun theLineWritersTakeNoFreeText() {
        files.filter { "HealthLines." in code(it) }.forEach { file ->
            FREE_TEXT.forEach { source -> assertFalse("${file.name} reads $source", source in code(file)) }
            assertNull("${file.name} reads a name that is not a class name", OTHER_NAME.find(code(file))?.value)
        }
    }

    @Test
    fun onlyTheAllowedSystemValuesAreRead() {
        files.forEach { file ->
            Regex("""Build\.[A-Z_]+(\.[A-Z_]+)?""").findAll(code(file)).map { it.value }.filterNot { it.startsWith("Build.VERSION_CODES") }
                .forEach { assertTrue("${file.name} reads $it", it in ALLOWED_BUILD) }
        }
    }

    @Test
    fun playingNeverComesFromTheScreensConnection() {
        files.forEach { assertFalse(it.name, "PlaybackConnection" in code(it)) }
    }

    @Test
    fun theLogReadsNoInjectedObject() {
        files.filter { it.name == "DiagnosticsLog.kt" || it.name == "MemoryReader.kt" }.forEach { file ->
            listOf("@Inject", "EntryPoint", "hiltViewModel").forEach { assertFalse("${file.name} holds $it", it in code(file)) }
        }
    }
}
