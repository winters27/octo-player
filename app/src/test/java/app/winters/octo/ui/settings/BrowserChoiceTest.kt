package app.winters.octo.ui.settings

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrowserChoiceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val url = "https://github.com/winters27/octo-player/issues/new?title=x"

    private fun handler(pkg: String) = ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = pkg; name = "$pkg.Main" } }

    private fun phoneWith(vararg packages: String) {
        // BrowserChoice asks only about probe(), so setting its list replaces every handler.
        shadowOf(context.packageManager).setResolveInfosForIntent(BrowserChoice.probe(), packages.map(::handler))
    }

    private fun opened() = BrowserChoice.intentFor(context, url)

    @Test
    fun theDefaultBrowserIsUsedByPackage() {
        phoneWith("org.mozilla.firefox", "com.android.chrome")
        val intent = opened()
        assertEquals("org.mozilla.firefox", intent.`package`)
        assertEquals(url, intent.dataString)
    }

    @Test
    fun theGitHubAppAsDefaultIsSkippedForTheNextBrowser() {
        phoneWith("com.github.android", "com.android.chrome")
        assertEquals("com.android.chrome", opened().`package`)
    }

    @Test
    fun theSystemChooserAsDefaultIsSkippedForARealBrowser() {
        phoneWith("android", "org.mozilla.firefox")
        assertEquals("org.mozilla.firefox", opened().`package`)
    }

    @Test
    fun withNothingButTheGitHubAppOrNothingAtAllTheIntentIsPlain() {
        phoneWith("com.github.android")
        assertNull(opened().`package`)
        phoneWith()
        val plain = opened()
        assertNull(plain.`package`)
        assertEquals(url, plain.dataString)
    }

    @Test
    fun theManifestAsksToSeeBrowsers() {
        val manifest = File(File(System.getProperty("octo.mainSources")!!).parentFile, "AndroidManifest.xml").readText()
        val block = manifest.substringAfter("<queries>").substringBefore("</queries>")
        assertTrue(block.contains("android.intent.action.VIEW"))
        assertTrue(block.contains("android.intent.category.BROWSABLE"))
        assertTrue(block.contains("""<data android:scheme="https" />"""))
    }
}
