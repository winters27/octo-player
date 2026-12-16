// Octo Connect's code on the phone, in the shared engine and on the wire carries no section
// banners: its files say what they are in their header and their names say the rest.
package app.winters.octo.connect

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ConnectSourceRulesTest {
    private val banner = Regex("""^\s*//\s*(-{3,}|={3,})""")

    private val sources = listOf(
        "src/main/java/app/winters/octo/connect",
        "src/main/java/app/winters/octo/ui/connect",
        "src/main/java/app/winters/octo/playback/ConnectFace.kt",
        "src/main/java/app/winters/octo/playback/ServicePhone.kt",
        "../shared/core/src/commonMain/kotlin/app/winters/octo/connect",
        "../subsonic/src/main/kotlin/app/winters/octo/subsonic/Connect.kt",
    )

    @Test
    fun connectCodeHasNoSectionBanners() {
        val files = sources.map(::File).flatMap { root -> root.walk().filter { it.isFile && it.extension == "kt" }.toList() }
        assertTrue("found the Connect sources", files.size >= 10)
        val found = files.flatMap { file -> file.readLines().withIndex().filter { banner.containsMatchIn(it.value) }.map { "${file.name}:${it.index + 1}" } }
        assertTrue("section banners: $found", found.isEmpty())
    }
}
