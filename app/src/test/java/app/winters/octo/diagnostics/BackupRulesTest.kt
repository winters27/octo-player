package app.winters.octo.diagnostics

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupRulesTest {
    private val xml = File(File(System.getProperty("octo.mainSources")!!).parentFile, "res/xml")

    private fun count(file: String, needle: String) = File(xml, file).readText().split(needle).size - 1

    private val device = """<exclude domain="file" path="datastore/device.preferences_pb" />"""
    private val live = """<exclude domain="file" path="datastore/live_radio.preferences_pb" />"""
    private val logs = """<exclude domain="file" path="logs/" />"""
    private val connect = """<exclude domain="file" path="datastore/connect.preferences_pb" />"""

    @Test
    fun theDeviceIdFileIsLeftOutOfEveryBackupAndTransfer() {
        assertEquals(2, count("data_extraction_rules.xml", device))
        assertEquals(1, count("backup_rules.xml", device))
    }

    @Test
    fun theRemoteControlFileWithThisPhonesNameIsLeftOutOfEveryBackupAndTransfer() {
        assertEquals(2, count("data_extraction_rules.xml", connect))
        assertEquals(1, count("backup_rules.xml", connect))
    }

    @Test
    fun theLogsFolderWithTheCrashReportsStaysOutAndTheOldExclusionStays() {
        assertEquals(2, count("data_extraction_rules.xml", logs))
        assertEquals(1, count("backup_rules.xml", logs))
        assertEquals(2, count("data_extraction_rules.xml", live))
        assertEquals(1, count("backup_rules.xml", live))
    }
}
