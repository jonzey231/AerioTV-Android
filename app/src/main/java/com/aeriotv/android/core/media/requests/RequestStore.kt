package com.aeriotv.android.core.media.requests

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.aeriotv.android.core.media.MediaScope
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.requestDataStore: DataStore<Preferences> by preferencesDataStore(name = "aerio_requests")

/** The ready board and whether to tell the person when something arrives. */
@Singleton
class RequestStore internal constructor(private val dataStore: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.requestDataStore)

    private val json = Json { ignoreUnknownKeys = true }

    val board: Flow<ReadyBoard> = kotlinx.coroutines.flow.combine(dataStore.data, MediaScope.changes) { prefs, suffix ->
        decode(prefs[MediaScope.stringKey("ready_board", suffix)])
    }.distinctUntilChanged()

    val notify: Flow<Boolean> = kotlinx.coroutines.flow.combine(dataStore.data, MediaScope.changes) { prefs, suffix ->
        prefs[MediaScope.boolKey("notify_ready", suffix)] ?: true
    }.distinctUntilChanged()

    suspend fun setNotify(on: Boolean) {
        val key = MediaScope.boolKey("notify_ready")
        dataStore.edit { it[key] = on }
    }

    suspend fun edit(change: (ReadyBoard) -> ReadyBoard) {
        val key = MediaScope.stringKey("ready_board")
        dataStore.edit { it[key] = json.encodeToString(ReadyBoard.serializer(), change(decode(it[key]))) }
    }

    suspend fun clearBoard() {
        val key = MediaScope.stringKey("ready_board")
        dataStore.edit { it.remove(key) }
    }

    private fun decode(text: String?): ReadyBoard =
        text?.let { runCatching { json.decodeFromString(ReadyBoard.serializer(), it) }.getOrNull() } ?: ReadyBoard()
}
