package app.winters.octo.diagnostics

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Handing the details on: one file, named by the words, readable by the app
// picked through the clip, with the subject and the chooser's title; a
// second share leaves one file; files of over an hour ago go; the provider
// reaches only the details folder, and the logs stay out of backups.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BugDetailsShareTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val now = 1_764_237_600_000L

    @Test
    fun theShareHandsOneReadableFile() {
        val uri = Uri.parse("content://app.winters.octo.files/details/octo-details-2026-11-27-1000.txt")
        val own = ComponentName("app.winters.octo", "app.winters.octo.system.ShareToImportActivity")
        val chooser = BugDetailsShare.intent(uri, own)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        // Octo takes shared text too: it is not offered its own report.
        assertEquals(listOf(own), chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)?.toList())
        assertEquals(BugDetailsFiles.word("shareTitle"), chooser.getCharSequenceExtra(Intent.EXTRA_TITLE).toString())
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals(uri, send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(BugDetailsFiles.word("shareTitle"), send.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals(uri, send.clipData!!.getItemAt(0).uri)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test
    fun theFileIsNamedByTheWordsAndASecondShareLeavesOne() {
        val into = folder.newFolder()
        BugDetailsShare.write(into, "first", now)
        val second = BugDetailsShare.write(into, "second", now + 60_000)!!
        val pattern = BugDetailsFiles.word("fileName")
        val named = Regex(Regex.escape(pattern.substringBefore('<')) + """\d{4}-\d{2}-\d{2}-\d{4}""" + Regex.escape(pattern.substringAfter('>')))
        assertTrue(second.name, named.matches(second.name))
        assertEquals(listOf(second.name), into.list()!!.toList())
        assertEquals("second", second.readText())
    }

    @Test
    fun filesOfOverAnHourAgoGo() {
        val into = folder.newFolder()
        val old = File(into, "old.txt").apply { writeText("a"); setLastModified(now - 61 * 60_000L) }
        val recent = File(into, "recent.txt").apply { writeText("b"); setLastModified(now - 10 * 60_000L) }
        BugDetailsShare.sweep(into, now)
        assertTrue(!old.exists() && recent.exists())
    }

    @Test
    fun theProviderReachesOnlyTheDetailsFolder() {
        val context: Context = ApplicationProvider.getApplicationContext()
        assertEquals(DETAILS_FOLDER, BugDetailsShare.folder(context).name)
        assertEquals(context.packageName + ".files", BugDetailsShare.authority(context))
        val paths = File("src/main/res/xml/details_files.xml").readText()
        assertEquals(1, Regex("""<[a-z-]+-path """).findAll(paths).count())
        assertTrue(paths.contains("""<cache-path name="details" path="details/" />"""))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val provider = manifest.substringAfter("androidx.core.content.FileProvider").substringBefore("</provider>")
        assertTrue(provider.contains("""android:authorities="${'$'}{applicationId}.files""""))
        assertTrue(provider.contains("""android:exported="false""""))
        assertTrue(provider.contains("""android:grantUriPermissions="true""""))
        assertTrue(provider.contains("""android:resource="@xml/details_files""""))
    }

    @Test
    fun theLogsStayOutOfAndroidsBackups() {
        val extraction = File("src/main/res/xml/data_extraction_rules.xml").readText()
        assertEquals(2, Regex(Regex.escape("""<exclude domain="file" path="logs/" />""")).findAll(extraction).count())
        assertTrue(File("src/main/res/xml/backup_rules.xml").readText().contains("""<exclude domain="file" path="logs/" />"""))
    }
}
