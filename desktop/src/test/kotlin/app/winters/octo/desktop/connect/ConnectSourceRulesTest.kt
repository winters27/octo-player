// Octo Connect's code on the desktop carries no section banners: its files say what they are in
// their header and their names say the rest.
package app.winters.octo.desktop.connect

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ConnectSourceRulesTest {
    private val banner = Regex("""^\s*//\s*(-{3,}|={3,})""")

    @Test
    fun connectCodeHasNoSectionBanners() {
        val files = File("src/main/kotlin/app/winters/octo/desktop/connect").walk().filter { it.isFile && it.extension == "kt" }.toList() +
            File("src/main/kotlin/app/winters/octo/desktop/ui/ConnectUi.kt")
        assertTrue("found the Connect sources", files.size >= 5 && files.all { it.isFile })
        val found = files.flatMap { file -> file.readLines().withIndex().filter { banner.containsMatchIn(it.value) }.map { "${file.name}:${it.index + 1}" } }
        assertTrue("section banners: $found", found.isEmpty())
    }
}
