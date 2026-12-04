package app.winters.octo.desktop.system

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private fun root(): File {
    var dir = File("").absoluteFile
    while (!File(dir, "settings.gradle.kts").exists() && !File(dir, "settings.gradle").exists()) dir = dir.parentFile ?: error("no repository root above ${File("").absolutePath}")
    return dir
}

class PackagingGuardsTest {
    @Test
    fun checkPackagedNativesIsWiredWithFinalizedByAndResolvesEachOs() {
        val gradle = File(root(), "desktop/build.gradle.kts").readText()
        for (w in listOf("checkPackagedNatives", "checkPackagedNativesRelease", "finalizedBy(check)", "Octo/app/resources", "Octo/lib/app/resources", "Octo.app/Contents/app/resources", "destinationDir", "--remap-path-prefix", "-Docto.build")) {
            assertTrue("build.gradle.kts lacks $w", w in gradle)
        }
        assertTrue(Regex("""if \(packsNatives\) \{\s*tasks\.jar \{ exclude""").containsMatchIn(gradle))
    }

    @Test
    fun theCrashWorkflowJobWaitsOnThePackageMatrixAndSurvivesItsFailure() {
        val yml = File(root(), ".github/workflows/desktop-installers.yml").readText()
        val job = yml.substringAfter("  crash-test-mac:").substringBefore("\n  publish:")
        for (w in listOf("needs: [version, package]", "!cancelled()", "codesign --verify --strict", "timeout-minutes: 10", "octo_audio::", "octo-desktop-macOS-ARM64")) {
            assertTrue("job lacks $w", w in job)
        }
    }
}
