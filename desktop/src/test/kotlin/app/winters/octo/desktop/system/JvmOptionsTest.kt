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
}
