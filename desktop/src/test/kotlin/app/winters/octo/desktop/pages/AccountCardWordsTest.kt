package app.winters.octo.desktop.pages

import org.junit.Assert.assertEquals
import org.junit.Test

// The Settings account card's server name: an address breaks only after its
// dots, never inside a word; a name of words is left as it is.
class AccountCardWordsTest {
    @Test
    fun anAddressBreaksOnlyAfterItsDots() {
        assertEquals("navidrome.​winters.​app", breaksAtDots("navidrome.winters.app"))
        assertEquals("Home server", breaksAtDots("Home server"))
        assertEquals("My music v2.0", breaksAtDots("My music v2.0"))
        assertEquals("localhost", breaksAtDots("localhost"))
    }
}
