package app.winters.octo.diagnostics

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import app.winters.octo.connection.MemoryPrefs
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashSettingsTest {
    @Test
    fun theSwitchIsOnUntilTurnedOffAndTurnsBackOn() = runBlocking {
        val settings = CrashSettings(MemoryPrefs())
        assertTrue(settings.current())
        settings.set(false)
        assertFalse(settings.current())
        assertFalse(settings.sendReports.first())
        settings.set(true)
        assertTrue(settings.current())
    }

    @Test
    fun aStoreThatCannotBeReadCountsAsOn() = runBlocking {
        val broken = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow { throw IOException("unreadable") }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = throw IOException("unwritable")
        }
        assertTrue(CrashSettings(broken).current())
    }
}
