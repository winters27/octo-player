package app.winters.octo.diagnostics.crash

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CrashIssueFormsPinTest {
    private fun blankDisabled(text: String): Boolean =
        text.lines().any { Regex("""^\s*blank_issues_enabled:\s*false\s*$""").matches(it) }

    @Test
    fun theDetectorReadsTheKeyAndSkipsComments() {
        assertTrue(blankDisabled("blank_issues_enabled: false"))
        assertTrue(blankDisabled("a: 1\n  blank_issues_enabled:   false  \n"))
        assertFalse(blankDisabled("# blank_issues_enabled: false"))
        assertFalse(blankDisabled("blank_issues_enabled: true"))
    }

    @Test
    fun theRepositoryRootIsFoundAndBlankIssuesStayAllowed() {
        val root = CrashFixtureFiles.root()
        assertTrue(File(root, ".github/workflows").isDirectory)
        val config = File(root, ".github/ISSUE_TEMPLATE/config.yml")
        if (config.isFile) assertFalse(blankDisabled(config.readText()))
    }
}
