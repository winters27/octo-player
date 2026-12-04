package app.winters.octo.desktop.system

import org.junit.Assert.assertEquals
import org.junit.Test

class EngineFramesTest {
    private fun stack(name: String) = EngineFramesTest::class.java.getResource("/engine-stacks/$name")!!.readText()

    @Test
    fun theThreadStackGivesWorkerParseAndDeckSpawnBare() {
        assertEquals(listOf("Worker.parse", "deck.spawn_bare"), EngineFrames.own(stack("thread.txt")))
    }

    @Test
    fun theCatchUnwindStackGivesPeriodReaderFetch() {
        assertEquals(listOf("PeriodReader.fetch"), EngineFrames.own(stack("catch-unwind.txt")))
    }

    @Test
    fun anAllUnknownStackGivesPlaceDeckRs() {
        assertEquals(emptyList<String>(), EngineFrames.own(stack("unknown.txt")))
        assertEquals("deck.rs", EngineFrames.place(EngineFrames.location("audio-engine/src/deck.rs:143:9"), emptyList()))
    }

    @Test
    fun hashesAndGenericListsAreStripped() {
        assertEquals("deck.run", EngineFrames.render("octo_audio::deck::run::h0123456789abcdef"))
        assertEquals("deck.run", EngineFrames.render("octo_audio[abc123]::deck::run"))
        assertEquals("deck.run", EngineFrames.render("octo_audio::deck::run::<u8, String>"))
        assertEquals("deck.run", EngineFrames.render("octo_audio::deck::run::{closure#3}"))
        assertEquals(null, EngineFrames.render("std::thread::Builder::spawn::<octo_audio::deck::run, ()>"))
        assertEquals("Worker.go", EngineFrames.render("<octo_audio::deck::Worker as std::ops::Drop>::go"))
        assertEquals("Drop.drop", EngineFrames.render("<std::vec::Vec<u8> as octo_audio::x::Drop>::drop"))
    }

    @Test
    fun aRegistryPathIsCutToItsCrate() {
        assertEquals(
            "symphonia/src/io.rs",
            EngineFrames.location("/home/u/.cargo/registry/src/index.crates.io-1949cf8c6b5b557f/symphonia-0.5.4/src/io.rs:10:5"),
        )
    }

    @Test
    fun aRustcLibraryPathIsCutToItsCrate() {
        assertEquals("core/src/option.rs", EngineFrames.location("/rustc/0123456789abcdef0123456789abcdef01234567/library/core/src/option.rs:2000:5"))
    }
}
