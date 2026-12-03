package app.winters.octo.diagnostics.crash

import org.junit.Assert.assertEquals
import org.junit.Test

class CrashSignatureTest {
    @Test
    fun theHashIsTheFirstSixteenHexOfTheSha256OfPlatformKindAndKeyLines() {
        assertEquals(
            "2bc995f44d3714b4",
            CrashSignature.hash("android", "crash", listOf("java.lang.IllegalStateException", "java.io.IOException", "a.b.C.m")),
        )
        assertEquals("b94283f3253cf9d3", CrashSignature.hash("android", "crash", emptyList()))
        assertEquals("83872ecdbc64680a", CrashSignature.hash("desktop", "native", listOf("A", "B")))
    }

    @Test
    fun digitsFoldToAHashIncludingTheMinusSign() {
        assertEquals("x#y#", CrashSignature.foldDigits("x-12y3"))
        assertEquals("a.B$#.run#", CrashSignature.frameKey("a.B$1", "run2"))
    }

    @Test
    fun aJvmSignatureReadsTheOuterTheInnerAndTheFirstFiveInnerFrames() {
        val frames = (1..8).map { JvmFrame("p.C$it", "m$it", "p.C$it.m$it(C.kt:$it)") }
        val lines = CrashSignature.jvmKeyLines("a.Outer1", "a.Inner", frames)
        assertEquals(listOf("a.Outer#", "a.Inner", "p.C#.m#", "p.C#.m#", "p.C#.m#", "p.C#.m#", "p.C#.m#"), lines)
        assertEquals(CrashSignature.hash("android", "crash", lines), CrashSignature.jvm("android", "crash", "a.Outer1", "a.Inner", frames))
    }
}
