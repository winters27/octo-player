// Settings > Playback > Remote control on this phone: whether Octo Connect is on, whether music
// here stops when another device starts playing, and the name this phone shows to the others.
// Kept in a store of its own that Android's backups leave out: a backup restored onto another
// phone must not bring this phone's name with it. Octo's own backup carries the two switches.
package app.winters.octo.connect

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

data class ConnectPrefs(
    val enabled: Boolean = true,
    val pauseWhenElsewhere: Boolean = true,
    val deviceName: String = "",
)

private val Context.connectPrefs by preferencesDataStore("connect")

private val ENABLED = booleanPreferencesKey("enabled")
private val PAUSE_ELSEWHERE = booleanPreferencesKey("pause_elsewhere")
private val DEVICE_NAME = stringPreferencesKey("device_name")

@Singleton
class ConnectSettings internal constructor(
    private val store: DataStore<Preferences>?,
    private val scope: CoroutineScope,
    start: ConnectPrefs = ConnectPrefs(),
) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.connectPrefs, CoroutineScope(SupervisorJob() + Dispatchers.IO))

    private val _prefs = MutableStateFlow(start)
    val prefs: StateFlow<ConnectPrefs> = _prefs.asStateFlow()

    init {
        store?.let { kept ->
            scope.launch {
                kept.data.collect { p ->
                    _prefs.value = ConnectPrefs(
                        enabled = p[ENABLED] ?: true,
                        pauseWhenElsewhere = p[PAUSE_ELSEWHERE] ?: true,
                        deviceName = p[DEVICE_NAME].orEmpty(),
                    )
                }
            }
        }
    }

    fun setEnabled(on: Boolean) = change({ it.copy(enabled = on) }) { it[ENABLED] = on }

    fun setPauseWhenElsewhere(on: Boolean) = change({ it.copy(pauseWhenElsewhere = on) }) { it[PAUSE_ELSEWHERE] = on }

    fun setDeviceName(name: String) {
        val kept = name.take(NAME_MAX)
        change({ it.copy(deviceName = kept) }) { it[DEVICE_NAME] = kept }
    }

    private fun change(now: (ConnectPrefs) -> ConnectPrefs, write: (MutablePreferences) -> Unit) {
        _prefs.value = now(_prefs.value)
        val kept = store ?: return
        scope.launch { kept.edit(write) }
    }

    companion object {
        const val NAME_MAX = 64

        /** Settings kept in memory only, for tests and screenshots. */
        fun inMemory(start: ConnectPrefs = ConnectPrefs()): ConnectSettings =
            ConnectSettings(null, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), start)
    }
}
