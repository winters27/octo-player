package app.winters.octo.discovery

import org.junit.Assert.assertEquals
import org.junit.Test

// A find asked for while the server saves no song found online ends unless
// the server's downloads list still holds it.
class PendingToForgetTest {
    @Test
    fun savesOnForgetsNothing() {
        assertEquals(emptyList<String>(), pendingToForget(listOf("f:a", "f:b"), emptySet(), savesOutside = true))
    }

    @Test
    fun savesOffKeepsListedAndForgetsUnlisted() {
        assertEquals(listOf("f:b"), pendingToForget(listOf("f:a", "f:b"), setOf("f:a"), savesOutside = false))
    }
}
