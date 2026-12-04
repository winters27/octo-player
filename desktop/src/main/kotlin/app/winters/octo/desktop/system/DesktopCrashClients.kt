package app.winters.octo.desktop.system

import app.winters.octo.desktop.server.Accounts
import app.winters.octo.diagnostics.crash.ClientOpen
import app.winters.octo.diagnostics.crash.CrashClients

class DesktopCrashClients(private val accounts: Accounts) : CrashClients {
    override suspend fun open(serverId: String): ClientOpen = accounts.crashClient(serverId)
}
