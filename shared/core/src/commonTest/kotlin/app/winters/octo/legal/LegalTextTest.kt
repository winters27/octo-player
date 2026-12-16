package app.winters.octo.legal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegalTextTest {
    @Test
    fun monospaceUpToThirtyPercentLargerTextThenTheBodyFace() {
        assertTrue(LegalText.monospaced(0.85f))
        assertTrue(LegalText.monospaced(1.0f))
        assertTrue(LegalText.monospaced(1.15f))
        assertTrue(LegalText.monospaced(1.3f))
        assertFalse(LegalText.monospaced(1.31f))
        assertFalse(LegalText.monospaced(1.5f))
        assertFalse(LegalText.monospaced(2.0f))
    }

    @Test
    fun trademarkLinksReadAsTheirWordsAndAddressesAsThemselves() {
        val raw = "# Octo name and logo\r\n\r\nThe license in [LICENSE](LICENSE) covers the code.\r\n" +
            "See [CONTRIBUTING.md](CONTRIBUTING.md).\r\n\r\nOpen an issue at <https://github.com/winters27/octo/issues>.\r\n"
        assertEquals(
            "# Octo name and logo\n\nThe license in LICENSE covers the code.\n" +
                "See CONTRIBUTING.md.\n\nOpen an issue at https://github.com/winters27/octo/issues.",
            LegalText.trademark(raw),
        )
    }

    @Test
    fun trademarkWithoutLinksIsUnchangedButForLineBreaks() {
        assertEquals("Say \"Octo\" in plain text.\nNo logo.", LegalText.trademark("Say \"Octo\" in plain text.\rNo logo.\n"))
    }

    @Test
    fun copyTextIsTheLicenseThenTheHeadingThenTheNotice() {
        assertEquals(
            "License words.\n\n\nTrademarks\n\nNotice words.\n",
            LegalText.copyText("License words.\n\n", "Trademarks", "\nNotice words."),
        )
    }
}
