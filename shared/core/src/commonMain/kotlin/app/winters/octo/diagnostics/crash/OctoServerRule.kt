package app.winters.octo.diagnostics.crash

// Whether the server is Octo: its status page answered at sign-in, it calls
// itself Octo, or it lists an Octo extension. The status page only answers at
// home, so away from home the extensions are what tell.
fun isOctoServer(probed: Boolean, serverType: String?, extensions: Set<String>): Boolean =
    probed || serverType.equals("octo", ignoreCase = true) || extensions.any { it.startsWith("octo") }

// What the keep-or-send rule reads about a stored server, from the stored list
// alone: its label, whether it is signed in, whether that sign-in is an API key
// and whether it is an Octo server by isOctoServer.
data class ServerFacts(val label: String, val signedIn: Boolean, val apiKey: Boolean, val octo: Boolean)

object CrashRules {
    // A report is kept on the device (never sent automatically) when the switch
    // is off, or its server is missing, signed out, signed in with an API key or
    // not Octo.
    fun kept(facts: ServerFacts?, switchOn: Boolean): Boolean =
        !switchOn || facts == null || !facts.signedIn || facts.apiKey || !facts.octo

    // The state a new report starts in: kept, or waiting to send.
    fun stateAtCollection(facts: ServerFacts?, switchOn: Boolean): CrashState =
        if (kept(facts, switchOn)) CrashState.Kept else CrashState.Waiting
}
