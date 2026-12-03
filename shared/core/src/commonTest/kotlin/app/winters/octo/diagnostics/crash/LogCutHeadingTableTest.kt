package app.winters.octo.diagnostics.crash

import org.junit.Assert.assertEquals
import org.junit.Test

class LogCutHeadingTableTest {
    @Test
    fun theHeadingsFileIsThePinnedOne() {
        val text = CrashFixtureFiles.text(CrashFixtureFiles.HEADINGS)
        assertEquals(CrashFixtureFiles.pin(CrashFixtureFiles.HEADINGS), CrashFixtureFiles.sha256(text))
        assertEquals("7718adafcffd89ead128b7f49f2c1d5448aee5ff6175ec1dc2928c86a2d3c615", CrashFixtureFiles.sha256(text))
    }

    @Test
    fun theEmbeddedTableIsTheFixture() {
        assertEquals(CrashFixtureFiles.text(CrashFixtureFiles.HEADINGS).trimEnd(), HeadingTable.JSON.replace("\r\n", "\n").trimEnd())
    }

    @Test
    fun theEmbeddedTableHoldsTheTenHeadingsTheBudgetsAndTheCutLines() {
        val table = HeadingTable.embedded
        assertEquals(10, table.headings().size)
        assertEquals(LogRole.Head, table.roleOf("Octo desktop:"))
        assertEquals(LogRole.Head, table.roleOf("Server:"))
        assertEquals(LogRole.Crash, table.roleOf("Last crash (raw):"))
        assertEquals(LogRole.Crash, table.roleOf("Panic:"))
        assertEquals(LogRole.History, table.roleOf("Exits (last report):"))
        assertEquals(LogRole.Log, table.roleOf("Memory log (newest last):"))
        assertEquals(null, table.roleOf("Crash: "))
        assertEquals(58_000, table.total)
        assertEquals(2_000, table.budget(LogRole.Head))
        assertEquals(30_000, table.budget(LogRole.Crash))
        assertEquals(6_000, table.budget(LogRole.History))
        assertEquals("(cut, the .txt file has the rest)", table.cutRest)
        assertEquals("(older lines cut, the .txt file has them)", table.cutOlder)
    }

    @Test
    fun aTableThatIsNotVersionOneWithKnownRolesIsRefused() {
        assertEquals(null, HeadingTable.parse("not json"))
        assertEquals(null, HeadingTable.parse(HeadingTable.JSON.replace("\"version\": 1", "\"version\": 2")))
        assertEquals(null, HeadingTable.parse(HeadingTable.JSON.replace("\"Server:\": \"head\"", "\"Server:\": \"top\"")))
    }
}
