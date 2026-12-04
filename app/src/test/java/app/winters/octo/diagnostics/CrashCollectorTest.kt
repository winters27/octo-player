package app.winters.octo.diagnostics

import app.winters.octo.diagnostics.crash.CollectorMarkers
import app.winters.octo.diagnostics.crash.CrashSignature
import app.winters.octo.diagnostics.crash.CrashState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashCollectorTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun rig() = CollectorRig(folder.newFolder("logs"))

    private fun markers(rig: CollectorRig) = CollectorMarkers(File(rig.logs, "collecting.json")).read().items

    @Test
    fun aNoteBecomesAReportWithItsOwnVersionBuildAndSystem() {
        val rig = rig()
        writeNote(rig.logs, T0 - HOUR, errorWith("boom"), "1.12.0", "112", "Android 14, Moto G")
        rig.run()
        val record = rig.store().list().single()
        assertEquals("crash", record.report.kind)
        assertEquals("android", record.report.platform)
        assertEquals("1.12.0", record.report.appVersion)
        assertEquals("112", record.report.build)
        assertEquals("Android 14, Moto G", record.report.system)
        assertEquals(CrashState.Waiting, record.state)
        assertEquals("s1", record.serverId)
        assertEquals(1, rig.count(CollectorEvent.Stored))
        assertTrue(markers(rig).isEmpty())
    }

    @Test
    fun anOlderNoteWithNoVersionTakesTheLaunchHoldingItsTimeAndThisPhonesSystem() {
        val rig = rig()
        writeLaunches(rig.logs, Step(T0 - 2 * HOUR, PHASE_FIRST_FRAME, version = "1.11.0", build = "111"))
        val bare = noteText(T0 - HOUR).replaceFirst(Regex(" version=\\S+ build=\\S+ system=.*"), "")
        File(rig.logs, CrashNotes.nameFor(T0 - HOUR)).writeText(bare)
        rig.run()
        val report = rig.store().list().single().report
        assertEquals("1.11.0", report.appVersion)
        assertEquals("111", report.build)
        assertEquals(THIS_SYSTEM, report.system)
    }

    @Test
    fun anOutOfMemoryCrashSaysRunsOutOfMemory() {
        val rig = rig()
        writeNote(rig.logs, T0 - HOUR, OutOfMemoryError("x").apply { stackTrace = errorWith().stackTrace })
        rig.run()
        assertEquals("runs out of memory", rig.store().list().single().report.problem)
    }

    @Test
    fun aNoteWithMoreFramesGivesTheLiveSignature() {
        val shared = Array(2) { StackTraceElement("app.winters.octo.shared.Base", "step$it", "Base.kt", 5 + it) }
        val cause = IllegalStateException("inner").apply { stackTrace = arrayOf(StackTraceElement("app.winters.octo.player.Engine", "decode", "Engine.kt", 9)) + shared }
        val outer = IllegalStateException("outer", cause).apply { stackTrace = arrayOf(StackTraceElement("app.winters.octo.player.Engine", "start", "Engine.kt", 3)) + shared }
        val withMore = noteText(T0 - HOUR, outer)
        assertTrue(withMore, "\t... 2 more" in withMore)
        val written = withMore.replace("\t... 2 more", shared.joinToString("\n") { "\tat $it" })

        val a = rig()
        File(a.logs, CrashNotes.nameFor(T0 - HOUR)).writeText(withMore)
        a.run()
        val b = CollectorRig(folder.newFolder("other"))
        File(b.logs, CrashNotes.nameFor(T0 - HOUR)).writeText(written)
        b.run()
        assertEquals(b.store().list().single().report.signature, a.store().list().single().report.signature)
        assertEquals(b.store().list().single().report.place, a.store().list().single().report.place)
    }

    @Test
    fun aNoteBeforeTheFirstRunsSevenDayWindowIsNotCollected() {
        val rig = rig()
        writeNote(rig.logs, T0 - 8 * DAY)
        rig.run()
        assertTrue(rig.store().list().isEmpty())
    }

    @Test
    fun afterARunTheWatermarkIsAtTheNoteAndASecondRunMakesNothingNew() {
        val rig = rig()
        writeNote(rig.logs, T0 - HOUR)
        rig.run()
        assertEquals(T0 - HOUR, rig.state()?.after?.get("notes"))
        rig.run()
        assertEquals(1, rig.store().list().size)
        assertEquals(1, rig.count(CollectorEvent.Stored))
    }

    @Test
    fun withTheSwitchOffOrAnUnqualifiedServerAReportIsKeptOnThePhone() {
        val off = rig().apply { switchOn = false }
        writeNote(off.logs, T0 - HOUR)
        off.run()
        assertEquals(CrashState.Kept, off.store().list().single().state)

        val navidrome = CollectorRig(folder.newFolder("nav")).apply { servers = kept(octoServer(octo = false)) }
        writeNote(navidrome.logs, T0 - HOUR)
        navidrome.run()
        assertEquals(CrashState.Kept, navidrome.store().list().single().state)

        val signedOut = CollectorRig(folder.newFolder("out")).apply { servers = kept(octoServer(signedIn = false)) }
        writeNote(signedOut.logs, T0 - HOUR)
        signedOut.run()
        assertEquals(CrashState.Kept, signedOut.store().list().single().state)
    }

    // The throw, the watermark and the marker.

    private fun threeNotes(rig: CollectorRig): Triple<File, File, File> {
        val a = writeNote(rig.logs, T0 - 3 * HOUR, errorWith("a"))
        val b = writeNote(rig.logs, T0 - 2 * HOUR, errorWith("b"))
        val c = writeNote(rig.logs, T0 - HOUR, errorWith("c"))
        return Triple(a, b, c)
    }

    @Test
    fun aThrowingItemLetsLaterItemsRunAndKeepsTheWatermark() {
        val rig = rig()
        val (a, b, c) = threeNotes(rig)
        rig.exitsOf = { _ ->
            b.delete()
            emptyList()
        }
        rig.run()
        assertEquals(2, rig.store().list().size)
        assertEquals(1, rig.count(CollectorEvent.Threw))
        val state = checkNotNull(rig.state())
        assertEquals(T0 - 3 * HOUR, state.after["notes"])
        assertEquals(listOf(c.name), state.doneKeys["notes"])
        assertEquals(1, markers(rig)[b.name]?.tries)
        assertEquals(true, markers(rig)[b.name]?.counted)
        assertNull(markers(rig)[a.name])
    }

    @Test
    fun aStoredItemBehindAHeldWatermarkIsNotRebuilt() {
        val rig = rig()
        val (_, b, c) = threeNotes(rig)
        rig.exitsOf = { _ ->
            b.delete()
            emptyList()
        }
        rig.run()
        assertEquals(2, rig.count(CollectorEvent.Stored))

        rig.exitsOf = { emptyList() }
        writeNote(rig.logs, T0 - 2 * HOUR, errorWith("b"))
        rig.run()
        assertEquals(3, rig.count(CollectorEvent.Stored))
        assertEquals(3, rig.store().list().size)
        val state = checkNotNull(rig.state())
        assertEquals(T0 - HOUR, state.after["notes"])
        assertTrue(state.doneKeys["notes"].orEmpty().isEmpty())
        assertTrue(c.exists())
    }

    @Test
    fun afterAThrowTwoStartsThatStopBeforeTheItemLeaveOneTry() {
        val rig = rig()
        val (_, b, _) = threeNotes(rig)
        rig.exitsOf = { _ ->
            b.delete()
            emptyList()
        }
        rig.run()
        assertEquals(1, markers(rig)[b.name]?.tries)
        rig.exitsOf = { throw IllegalStateException("exit records unavailable") }
        rig.run()
        rig.run()
        assertEquals(2, rig.times(CollectorEvent.RunFailed))
        assertEquals(1, markers(rig)[b.name]?.tries)
        assertEquals(true, markers(rig)[b.name]?.counted)
    }

    @Test
    fun aFailureReadingTheInputsLeavesOneWordAndChangesNothing() {
        val rig = rig()
        writeNote(rig.logs, T0 - HOUR)
        rig.exitsOf = { throw IllegalStateException("no") }
        rig.run()
        assertEquals(1, rig.times(CollectorEvent.RunFailed))
        assertNull(rig.state())
        assertTrue(rig.store().list().isEmpty())
    }

    @Test
    fun aStoreThatCannotBeWrittenEndsTheRunWithTheMarkerClearedAndTheWatermarkWhereItWas() {
        val rig = rig()
        File(rig.logs, "crash-reports").writeText("a file where the folder belongs")
        writeNote(rig.logs, T0 - HOUR)
        rig.run()
        assertEquals(1, rig.times(CollectorEvent.WriteFailed))
        assertTrue(markers(rig).isEmpty())
        assertEquals(T0 - 7 * DAY, rig.state()?.after?.get("notes"))
    }

    // The launch loop and its held report.

    private fun loopHistory(rig: CollectorRig) =
        writeLaunches(rig.logs, Step(T0 - 3 * HOUR), Step(T0 - 2 * HOUR), Step(T0 - HOUR, PHASE_FIRST_FRAME))

    @Test
    fun aLaunchReportIsDroppedWhenACrashReportCoversItsSpan() {
        val rig = rig()
        rig.seedState(T0 - 10 * DAY)
        loopHistory(rig)
        rig.exitsOf = { _ -> listOf(exitOf(EXIT_CRASH, T0 - 3 * HOUR + 1_000, pid = 11)) }
        rig.run()
        val left = rig.store().list()
        assertEquals(listOf("crash"), left.map { it.report.kind })
        assertEquals(1, rig.count(CollectorEvent.Held))
        assertEquals(1, rig.count(CollectorEvent.Dropped))
        assertEquals(0, rig.count(CollectorEvent.Released))
        assertTrue(HeldSpans(File(rig.logs, "launch-held.json")).read().isEmpty())
    }

    @Test
    fun aLaunchReportIsReleasedWhenNothingCoversItsSpan() {
        val rig = rig()
        rig.seedState(T0 - HOUR)
        loopHistory(rig)
        rig.exitsOf = { _ -> listOf(exitOf(EXIT_CRASH, T0 - 3 * HOUR + 1_000, pid = 11)) }
        rig.run()
        val record = rig.store().list().single()
        assertEquals("launch", record.report.kind)
        assertEquals(CrashState.Waiting, record.state)
        assertEquals("closes during launch", record.report.problem)
        assertEquals(1, rig.count(CollectorEvent.Held))
        assertEquals(1, rig.count(CollectorEvent.Released))
        assertEquals(0, rig.count(CollectorEvent.Dropped))
    }

    @Test
    fun aHeldLaunchReportFoundAtALaterStartIsSettledFromItsSavedSpan() {
        val rig = rig()
        rig.seedState(T0 - 10 * DAY)
        val held = reportOf("launch", "launch:1", T0 - 3 * HOUR)
        rig.store().put(held, CrashState.Held, "s1", releaseAt = T0 + 10_000)
        HeldSpans(File(rig.logs, "launch-held.json")).add(held.id, T0 - 3 * HOUR, T0 - HOUR)
        writeNote(rig.logs, T0 - 2 * HOUR)
        rig.run()
        assertEquals(listOf("crash"), rig.store().list().map { it.report.kind })
        assertEquals(1, rig.count(CollectorEvent.Dropped))
    }

    @Test
    fun aHeldLaunchReportWithNothingInItsSpanIsReleasedAtALaterStart() {
        val rig = rig()
        rig.seedState(T0 - 10 * DAY)
        val held = reportOf("launch", "launch:1", T0 - 3 * HOUR)
        rig.store().put(held, CrashState.Held, "s1", releaseAt = T0 + 10_000)
        HeldSpans(File(rig.logs, "launch-held.json")).add(held.id, T0 - 3 * HOUR, T0 - HOUR)
        rig.run()
        assertEquals(CrashState.Waiting, rig.store().get(held.id)?.state)
        assertEquals(1, rig.count(CollectorEvent.Released))
        assertTrue(HeldSpans(File(rig.logs, "launch-held.json")).read().isEmpty())
    }

    @Test
    fun theLaunchRecordedByThisProcessIsNeverALoop() {
        val rig = rig()
        rig.seedState(T0 - HOUR)
        writeLaunches(rig.logs, Step(T0 - 2 * HOUR), Step(T0))
        rig.processStart = T0
        rig.exitsOf = { _ -> listOf(exitOf(EXIT_CRASH, T0 - 2 * HOUR + 1_000, pid = 11)) }
        rig.run()
        assertTrue(rig.store().list().isEmpty())
        assertEquals(0, rig.count(CollectorEvent.Held))
    }

    @Test
    fun onAndroid10TheLaunchesOwnRecordIsTheProofAndNoExitRecordIsAsked() {
        val rig = rig().apply { sdk = 29 }
        rig.seedState(T0 - HOUR)
        loopHistory(rig)
        var asked = false
        rig.exitsOf = { _ ->
            asked = true
            emptyList()
        }
        rig.run()
        assertFalse(asked)
        assertEquals(listOf("launch"), rig.store().list().map { it.report.kind })
    }

    // Exit records.

    @Test
    fun aNativeCrashMakesAReportFromItsTombstone() {
        val rig = rig()
        rig.exitsOf = { _ -> listOf(exitOf(EXIT_NATIVE, T0 - HOUR, pid = 21, status = 6, trace = tombstoneSample())) }
        rig.run()
        val report = rig.store().list().single().report
        assertEquals("native", report.kind)
        assertEquals("SIGABRT", report.problem)
        assertEquals("SIGABRT", report.top.first())
        val keys = listOf("SIGABRT", "Fatal signal # (SIGABRT), code # in tid # at # (RenderThread)", "libaudio.so!AudioEngine::render(float*)")
        assertEquals(CrashSignature.hash("android", "native", keys), report.signature)
    }

    @Test
    fun onAndroid11ANativeCrashIsTheSignalAloneAndSaysNoTombstoneWasKept() {
        val rig = rig().apply { sdk = 30 }
        rig.exitsOf = { _ -> listOf(exitOf(EXIT_NATIVE, T0 - HOUR, pid = 21, status = 11, trace = tombstoneSample())) }
        rig.run()
        val report = rig.store().list().single().report
        assertEquals("SIGSEGV", report.problem)
        assertEquals(CrashSignature.hash("android", "native", listOf("SIGSEGV")), report.signature)
        assertTrue(report.details, "The system kept no tombstone for this crash." in report.details)
    }

    @Test
    fun aFreezeMakesAReportFromItsTraceAndOneWithNoTraceMakesNone() {
        val rig = rig()
        rig.exitsOf = { _ ->
            listOf(
                exitOf(EXIT_ANR, T0 - 2 * HOUR, pid = 31, trace = ANR_TRACE.toByteArray()),
                exitOf(EXIT_ANR, T0 - HOUR, pid = 32, trace = null),
            )
        }
        rig.run()
        val report = rig.store().list().single().report
        assertEquals("freeze", report.kind)
        assertEquals("freezes", report.problem)
        assertEquals("Octo stopped responding (input)", report.top.first())
        assertTrue(report.place, report.place.endsWith("Waiter.block"))
    }

    @Test
    fun aCrashWithNoNoteOnTheFirstRunMakesNoReport() {
        val rig = rig()
        rig.exitsOf = { _ -> listOf(exitOf(EXIT_CRASH, T0 - HOUR, pid = 41)) }
        rig.run()
        assertTrue(rig.store().list().isEmpty())
    }

    @Test
    fun aCrashWithNoNoteAfterTheFirstRunMakesAClosesUnexpectedlyReport() {
        val rig = rig()
        rig.seedState(T0 - 10 * DAY)
        rig.exitsOf = { _ -> listOf(exitOf(EXIT_CRASH, T0 - HOUR, pid = 41)) }
        rig.run()
        val report = rig.store().list().single().report
        assertEquals("closes unexpectedly", report.problem)
        assertEquals("crash", report.kind)
    }

    @Test
    fun aCrashWithANoteWithinTenSecondsMakesOnlyTheNotesReport() {
        val rig = rig()
        rig.seedState(T0 - 10 * DAY)
        writeNote(rig.logs, T0 - HOUR)
        rig.exitsOf = { _ -> listOf(exitOf(EXIT_CRASH, T0 - HOUR + 3_000, pid = 41)) }
        rig.run()
        val reports = rig.store().list().map { it.report }
        assertEquals(1, reports.size)
        assertFalse(reports.single().place.isEmpty())
        assertTrue(reports.single().problem != "closes unexpectedly")
    }

    @Test
    fun aCrashOlderThanTheOldestKeptNoteMakesNoReportBecauseItsNoteHasRolledAway() {
        val rig = rig()
        rig.seedState(T0 - 10 * DAY)
        writeNote(rig.logs, T0 - HOUR)
        rig.exitsOf = { _ -> listOf(exitOf(EXIT_CRASH, T0 - 5 * HOUR, pid = 41)) }
        rig.run()
        assertEquals(1, rig.store().list().size)
    }
}
