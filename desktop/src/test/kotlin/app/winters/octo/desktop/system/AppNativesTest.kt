package app.winters.octo.desktop.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

// JNA is pointed at the app's folder only when its libraries are there,
// so a build run from source keeps finding them on the class path.
class AppNativesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun theAppsOwnLibrariesAreUsedOnlyWhereTheyAre() {
        assertNull(appNativesFolder(null))
        assertNull(appNativesFolder(""))
        assertNull(appNativesFolder(folder.root.path))
        File(folder.root, System.mapLibraryName("jnidispatch")).writeText("")
        assertEquals(folder.root, appNativesFolder(folder.root.path))
    }

    @Test
    fun theEnginesFolderJoinsTheLibraryPathWithoutTheBootPathWhenJnaIsNotThere() {
        val dir = java.nio.file.Files.createTempDirectory("octo-natives").toFile()
        File(dir, System.mapLibraryName("octo_audio")).writeText("x")
        val bootBefore = System.getProperty("jna.boot.library.path")
        val libBefore = System.getProperty("jna.library.path")
        try {
            System.clearProperty("jna.boot.library.path")
            System.clearProperty("jna.library.path")
            useAppNatives(dir.path)
            assertEquals(dir.path, System.getProperty("jna.library.path"))
            assertEquals(null, System.getProperty("jna.boot.library.path"))
        } finally {
            bootBefore?.let { System.setProperty("jna.boot.library.path", it) } ?: System.clearProperty("jna.boot.library.path")
            libBefore?.let { System.setProperty("jna.library.path", it) } ?: System.clearProperty("jna.library.path")
            dir.deleteRecursively()
        }
    }
}
