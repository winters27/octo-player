package app.winters.octo.desktop.system

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// The app's JVM options keep skiko's asked-for collections concurrent; the
// packaged run's gc.log is where that shows at run time.
class JvmOptionsTest {
    // Fails without the change: the flag is not in the app's options.
    @Test
    fun skikosAskedForCollectionsRunConcurrently() {
        val script = File("build.gradle.kts").readText().replace("\r\n", "\n")
        val block = Regex("""jvmArgs\(\s*"-Xms64m"[^)]*\)""").find(script)?.value
        assertNotNull("the app's jvmArgs block with its heap options", block)
        assertTrue(block, block!!.contains("\"-XX:+ExplicitGCInvokesConcurrent\","))
    }

    // The Mac's disk image opens straight to its window: the license page is
    // only for the Windows installer and the Linux packages (on a Mac,
    // jpackage makes it an Agree/Disagree sheet the GPL does not ask for).
    @Test
    fun theMacDiskImageHasNoLicenseSheet() {
        val script = File("build.gradle.kts").readText()
        assertTrue(script.contains("if (!System.getProperty(\"os.name\").startsWith(\"Mac\")) licenseFile = rootProject.file(\"LICENSE\")"))
        assertTrue(!Regex("""(?m)^\s*licenseFile = """).containsMatchIn(script))
    }

    // The graphics card cache's cap is one key in gradle.properties, which the
    // app and the opt-in Wayland build both read.
    @Test
    fun theGpuCacheCapComesFromOneKey() {
        val properties = File("../gradle.properties").readText().replace("\r\n", "\n")
        assertTrue(properties, Regex("""(?m)^octo\.gpuCacheLimit=\d+[kmg]$""").containsMatchIn(properties))
        val script = File("build.gradle.kts").readText()
        assertTrue(script.contains("\"-Dskiko.gpu.resourceCacheLimit=\${providers.gradleProperty(\"octo.gpuCacheLimit\").get()}\""))
        assertTrue(!script.contains("resourceCacheLimit=64m"))
        for (wayland in listOf("../desktop-wayland/build.gradle.kts", "../wayland-probe/build.gradle.kts")) {
            assertTrue(wayland, File(wayland).readText().contains("providers.gradleProperty(\"octo.gpuCacheLimit\")"))
        }
    }
}
