package com.aeriotv.android.core.media

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import com.aeriotv.android.core.media.state.ContinueHide
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val Context.plexContinueDataStore: DataStore<Preferences> by preferencesDataStore(name = "aerio_plex_continue")

/** Which Plex titles this device took out of Continue Watching. Kept per device, like Notify Me. */
@Singleton
class ServerContinueStore internal constructor(private val dataStore: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.plexContinueDataStore)

    private val serializer = MapSerializer(String.serializer(), Long.serializer())

    val hidden: Flow<Map<String, Long>> =
        kotlinx.coroutines.flow.combine(dataStore.data, MediaScope.changes) { prefs, suffix ->
            decode(prefs[MediaScope.stringKey("hidden", suffix)])
        }.distinctUntilChanged()

    suspend fun hide(key: String, lastViewedAt: Long) {
        val hiddenKey = MediaScope.stringKey("hidden")
        dataStore.edit {
            it[hiddenKey] = Json.encodeToString(serializer, ContinueHide.hide(decode(it[hiddenKey]), key, lastViewedAt))
        }
    }

    suspend fun clear() {
        val hiddenKey = MediaScope.stringKey("hidden")
        dataStore.edit { it.remove(hiddenKey) }
    }

    private fun decode(text: String?): Map<String, Long> =
        text?.let { runCatching { Json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()
}
