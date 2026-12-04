package app.winters.octo.data

import javax.inject.Inject
import javax.inject.Singleton

// Told after every successful sign-in (a new server, a re-sign-in, a switch).
// A listener that throws is let go.
@Singleton
class SignInHook @Inject constructor() {
    @Volatile
    var listener: (() -> Unit)? = null

    fun signedIn() {
        runCatching { listener?.invoke() }
    }
}
