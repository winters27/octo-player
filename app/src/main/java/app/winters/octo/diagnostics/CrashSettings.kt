package app.winters.octo.diagnostics

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.crashPrefs by preferencesDataStore("crash_reports")

private val SEND = booleanPreferencesKey("send")

// Whether crash reports go to the person's Octo server by themselves. On
// until turned off; a store that cannot be read counts as on.
@Singleton
class CrashSettings internal constructor(private val data: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.crashPrefs)

    val sendReports: Flow<Boolean> = data.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }.map { it[SEND] ?: true }

    suspend fun current(): Boolean = sendReports.first()

    suspend fun set(on: Boolean) {
        data.edit { it[SEND] = on }
    }
}
