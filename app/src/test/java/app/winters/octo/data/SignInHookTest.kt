package app.winters.octo.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SignInHookTest {
    @Test
    fun withNoListenerASignInIsNoCall() {
        SignInHook().signedIn()
    }

    @Test
    fun theListenerIsToldOncePerSignIn() {
        val hook = SignInHook()
        var told = 0
        hook.listener = { told++ }
        hook.signedIn()
        hook.signedIn()
        assertEquals(2, told)
    }

    @Test
    fun aListenerThatThrowsNeverFailsTheSignIn() {
        val hook = SignInHook()
        hook.listener = { throw IllegalStateException("boom") }
        hook.signedIn()
    }
}
