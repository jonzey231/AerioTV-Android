package com.aeriotv.android.core.media.seerr

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.aeriotv.android.core.media.MediaScope
import androidx.datastore.preferences.preferencesDataStore
import com.aeriotv.android.core.security.CredentialCipher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.seerrDataStore: DataStore<Preferences> by preferencesDataStore(name = "aerio_seerr")

/** [session] is null when the sign-in has ended and has to be done again. */
data class SeerrSetup(
    val baseUrl: String,
    val session: String?,
    /** An optional second address for the same server on the home network, tried first. */
    val localUrl: String? = null,
    /** The media server it adds to ("Plex", "Emby"), as it said when connected; null when not known. */
    val serverKind: String? = null,
) {
    /** Signed in to with the Plex account: no kind is one connected before kinds were kept. */
    val viaPlex: Boolean get() = serverKind == null || serverKind == com.aeriotv.android.core.media.server.ServerKind.PLEX.label
}

/** The request server on this device. Address and sign-in are encrypted at rest. */
@Singleton
class SeerrStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val cipher: CredentialCipher,
) {
    @Inject constructor(@ApplicationContext context: Context, cipher: CredentialCipher) :
        this(context.seerrDataStore, cipher)

    val setup: Flow<SeerrSetup?> = kotlinx.coroutines.flow.combine(dataStore.data, MediaScope.changes) { prefs, s ->
        val url = cipher.decrypt(prefs[MediaScope.stringKey("seerr_url", s)]) ?: return@combine null
        SeerrSetup(
            url,
            cipher.decrypt(prefs[MediaScope.stringKey("seerr_session", s)]),
            cipher.decrypt(prefs[MediaScope.stringKey("seerr_local_url", s)]),
            prefs[MediaScope.stringKey("seerr_server_kind", s)],
        )
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    /**
     * The request server as the active profile may use it: none on a Kids profile, so every
     * request button, row and search result disappears there. Settings and sync read [setup].
     */
    val available: Flow<SeerrSetup?> =
        kotlinx.coroutines.flow.combine(setup, com.aeriotv.android.core.profiles.ProfileRoles.active) { s, role ->
            SeerrAccess.visible(s, role)
        }.distinctUntilChanged()

    suspend fun connect(baseUrl: String, session: String, localUrl: String? = null, serverKind: String? = null) {
        val url = MediaScope.stringKey("seerr_url")
        val sessionKey = MediaScope.stringKey("seerr_session")
        val local = MediaScope.stringKey("seerr_local_url")
        val kind = MediaScope.stringKey("seerr_server_kind")
        dataStore.edit {
            it[url] = cipher.encrypt(baseUrl).orEmpty()
            it[sessionKey] = cipher.encrypt(session).orEmpty()
            if (localUrl != null) it[local] = cipher.encrypt(localUrl).orEmpty() else it.remove(local)
            if (serverKind != null) it[kind] = serverKind else it.remove(kind)
        }
    }

    /** A new sign-in to the same server; the addresses stay as they were. */
    suspend fun renewSession(session: String) {
        val key = MediaScope.stringKey("seerr_session")
        dataStore.edit { it[key] = cipher.encrypt(session).orEmpty() }
    }

    suspend fun endSession() {
        val key = MediaScope.stringKey("seerr_session")
        dataStore.edit { it.remove(key) }
    }

    suspend fun disconnect() {
        val keys = listOf("seerr_url", "seerr_session", "seerr_local_url", "seerr_server_kind").map { MediaScope.stringKey(it) }
        dataStore.edit { prefs -> keys.forEach { prefs.remove(it) } }
    }
}
