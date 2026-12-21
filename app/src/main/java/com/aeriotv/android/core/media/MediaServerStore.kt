package com.aeriotv.android.core.media

import com.aeriotv.android.core.profiles.ProfileScope
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aeriotv.android.core.media.emby.EmbyServer
import com.aeriotv.android.core.media.emby.EmbyServerCodec
import com.aeriotv.android.core.media.emby.EmbySetup
import com.aeriotv.android.core.media.emby.EmbySignIn
import com.aeriotv.android.core.media.emby.EmbyTag
import com.aeriotv.android.core.media.plex.PlexServer
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.plex.PlexServerCodec
import com.aeriotv.android.core.media.state.PendingReports
import com.aeriotv.android.core.security.CredentialCipher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private val Context.mediaServerDataStore: DataStore<Preferences> by preferencesDataStore(name = "aerio_media_server")

/** What is signed in. [server] is null until one has been picked. */
data class PlexSetup(
    val accountToken: String,
    val accountName: String,
    val accountHasPass: Boolean,
    val server: PlexServer?,
    /** Keys of the libraries to show. Null means all of them. */
    val libraryKeys: Set<String>?,
)

/** The media server sign-in on this device. Tokens and addresses are encrypted at rest. */
@Singleton
class MediaServerStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val cipher: CredentialCipher,
    private val clock: () -> Long,
) {
    @Inject constructor(@ApplicationContext context: Context, cipher: CredentialCipher) :
        this(context.mediaServerDataStore, cipher, System::currentTimeMillis)

    init {
        // The setting is read once; the keys below follow the active profile from then on.
        CoroutineScope(Dispatchers.IO).launch {
            MediaScope.setPerProfile(dataStore.data.first()[PER_PROFILE] == true)
        }
    }

    val plex: Flow<PlexSetup?> = combine(dataStore.data, MediaScope.changes) { prefs, s ->
        val token = cipher.decrypt(prefs[MediaScope.stringKey("plex_token", s)]) ?: return@combine null
        PlexSetup(
            accountToken = token,
            accountName = prefs[MediaScope.stringKey("plex_account_name", s)].orEmpty(),
            accountHasPass = prefs[MediaScope.boolKey("plex_account_pass", s)] == true,
            server = cipher.decrypt(prefs[MediaScope.stringKey("plex_server", s)])?.let(PlexServerCodec::decode),
            libraryKeys = prefs[MediaScope.setKey("plex_libraries", s)],
        )
    }.flowOn(Dispatchers.IO)

    /**
     * The Emby server signed in to, or null. Kept under its own "emby_" keys, apart from Plex's
     * and from what is shared between devices. Token and address are encrypted at rest.
     */
    val emby: Flow<EmbySetup?> = combine(dataStore.data, MediaScope.changes) { prefs, s ->
        val token = cipher.decrypt(prefs[MediaScope.stringKey("emby_token", s)]) ?: return@combine null
        val server = cipher.decrypt(prefs[MediaScope.stringKey("emby_server", s)])?.let(EmbyServerCodec::decode) ?: return@combine null
        EmbySetup(
            server = server,
            userId = prefs[MediaScope.stringKey("emby_user_id", s)] ?: return@combine null,
            userName = prefs[MediaScope.stringKey("emby_user_name", s)].orEmpty(),
            token = token,
            libraryKeys = prefs[MediaScope.setKey("emby_libraries", s)],
        )
    }.flowOn(Dispatchers.IO)

    /** Keeps an Emby sign-in: the token the server returned, never a password. */
    suspend fun signInEmby(server: EmbyServer, signIn: EmbySignIn) {
        val k = EmbyKeys()
        dataStore.edit {
            val previous = cipher.decrypt(it[k.server])?.let(EmbyServerCodec::decode)
            if (previous?.id != server.id) it.remove(k.libraries)
            // Held reports belong to the account that made them: never send them to another one.
            if (previous != null && (previous.id != server.id || it[k.userId] != signIn.userId)) {
                dropEmbyReports(it, EmbyTag.of(previous.id))
            }
            it[k.token] = cipher.encrypt(signIn.token).orEmpty()
            it[k.server] = cipher.encrypt(EmbyServerCodec.encode(server)).orEmpty()
            it[k.userId] = signIn.userId
            it[k.userName] = signIn.userName
            it[k.changed] = now()
        }
    }

    /**
     * Takes another device's Emby sign-in in one write: the sign-in, its libraries and [stamp], the
     * time of the change it came from (0 when not known, so any synced copy wins).
     */
    suspend fun adoptEmby(server: EmbyServer, signIn: EmbySignIn, libraries: Set<String>?, stamp: Long) {
        val k = EmbyKeys()
        dataStore.edit {
            val previous = cipher.decrypt(it[k.server])?.let(EmbyServerCodec::decode)
            if (previous != null && (previous.id != server.id || it[k.userId] != signIn.userId)) {
                dropEmbyReports(it, EmbyTag.of(previous.id))
            }
            // Encrypting again gives new bytes: only a changed sign-in is written.
            if (cipher.decrypt(it[k.token]) != signIn.token) it[k.token] = cipher.encrypt(signIn.token).orEmpty()
            if (previous != server) it[k.server] = cipher.encrypt(EmbyServerCodec.encode(server)).orEmpty()
            it[k.userId] = signIn.userId
            it[k.userName] = signIn.userName
            if (libraries == null) it.remove(k.libraries) else it[k.libraries] = libraries
            it[k.changed] = stamp
        }
    }

    /** Null shows all of them. */
    suspend fun setEmbyLibraries(keys: Set<String>?) {
        val k = EmbyKeys()
        dataStore.edit {
            if (keys == it[k.libraries]) return@edit
            if (keys == null) it.remove(k.libraries) else it[k.libraries] = keys
            it[k.changed] = now()
        }
    }

    /** When this profile's Emby sign-in, server, libraries or request session last changed (Unix seconds, 0 never). */
    suspend fun embyAccountStamp(): Long = dataStore.data.first()[EmbyKeys().changed] ?: 0L

    suspend fun setEmbyAccountStamp(seconds: Long) {
        val key = EmbyKeys().changed
        dataStore.edit { it[key] = seconds }
    }

    /** Something the Emby sign-in carries changed outside the store (the request session): send it again. */
    suspend fun touchEmbyAccount() {
        val key = EmbyKeys().changed
        dataStore.edit { it[key] = now() }
    }

    /** Forgets the Emby sign-in and its held reports; Plex's are untouched. */
    suspend fun signOutEmby() {
        val k = EmbyKeys()
        dataStore.edit {
            val server = cipher.decrypt(it[k.server])?.let(EmbyServerCodec::decode)
            listOf(k.token, k.server, k.userId, k.userName).forEach(it::remove)
            it.remove(k.libraries)
            if (server != null) dropEmbyReports(it, EmbyTag.of(server.id))
            it[k.changed] = now()
        }
    }

    private fun dropEmbyReports(prefs: androidx.datastore.preferences.core.MutablePreferences, tag: String) {
        val key = Keys().pending
        val all = PendingReports.decode(prefs[key])
        val kept = all.filterNot { r -> ServerRef.tagOf(r.ratingKey) == tag }
        if (kept.size == all.size) return
        if (kept.isEmpty()) prefs.remove(key) else prefs[key] = PendingReports.encode(kept)
    }

    private class EmbyKeys(s: String = MediaScope.suffixNow()) {
        val token = MediaScope.stringKey("emby_token", s)
        val server = MediaScope.stringKey("emby_server", s)
        val userId = MediaScope.stringKey("emby_user_id", s)
        val userName = MediaScope.stringKey("emby_user_name", s)
        val libraries = MediaScope.setKey("emby_libraries", s)
        val changed = longPreferencesKey(EMBY_CHANGED + s)
    }

    /** When this profile's sign-in, server or libraries last changed (Unix seconds, 0 never). */
    suspend fun accountStamp(): Long = dataStore.data.first()[Keys().changed] ?: 0L

    suspend fun setAccountStamp(seconds: Long) {
        val key = Keys().changed
        dataStore.edit { it[key] = seconds }
    }

    /** Moves when any profile's Plex sign-in, server or libraries change. */
    val accountStamps: Flow<String> = stamps(CHANGED)

    /** Moves when any profile's Emby sign-in, libraries or request session change. */
    val embyAccountStamps: Flow<String> = stamps(EMBY_CHANGED)

    private fun stamps(prefix: String): Flow<String> = dataStore.data
        .map { prefs -> prefs.asMap().filterKeys { it.name.startsWith(prefix) }.map { "${it.key.name}=${it.value}" }.sorted().joinToString() }
        .distinctUntilChanged()

    private fun now() = clock() / 1000

    /** Whether the default profile, which sets the household up, is signed in. */
    suspend fun defaultSignedIn(): Boolean =
        dataStore.data.first()[MediaScope.stringKey("plex_token", "")] != null

    /** "Not Now" on the sign-in card, kept for each profile whether or not accounts are shared. */
    val promptDismissed: Flow<Boolean> = combine(dataStore.data, ProfileScope.token) { prefs, token ->
        prefs[dismissedKey(token)] == true
    }.distinctUntilChanged()

    suspend fun dismissPrompt() {
        val key = dismissedKey(ProfileScope.current())
        dataStore.edit { it[key] = true }
    }

    private fun dismissedKey(token: String) =
        booleanPreferencesKey("plex_prompt_dismissed" + MediaScope.suffix(perProfile = true, token = token))

    /** Whether each non-default AerioTV profile signs in to Plex on its own. Off: all share one sign-in. */
    val perProfile: Flow<Boolean> = dataStore.data.map { it[PER_PROFILE] == true }

    suspend fun setPerProfile(on: Boolean) {
        dataStore.edit { it[PER_PROFILE] = on }
        MediaScope.setPerProfile(on)
    }

    /**
     * Copies the signed-in account, server and library choice of the current profile to [profileIds].
     * The default profile is "" and keeps its own keys.
     */
    suspend fun applyToProfiles(profileIds: List<String>) {
        val from = MediaScope.suffixNow()
        dataStore.edit { prefs ->
            // Emby's sign-in travels with Plex's: held reports in the target are dropped for both.
            val names = listOf("plex_token", "plex_account_name", "plex_server", "emby_token", "emby_server", "emby_user_id", "emby_user_name")
            for (id in profileIds) {
                val to = MediaScope.suffix(perProfile = true, token = id)
                if (to == from) continue
                names.forEach { n ->
                    val value = prefs[MediaScope.stringKey(n, from)]
                    if (value != null) prefs[MediaScope.stringKey(n, to)] = value else prefs.remove(MediaScope.stringKey(n, to))
                }
                prefs[MediaScope.boolKey("plex_account_pass", to)] = prefs[MediaScope.boolKey("plex_account_pass", from)] == true
                prefs[MediaScope.setKey("plex_libraries", from)]?.let { prefs[MediaScope.setKey("plex_libraries", to)] = it }
                    ?: prefs.remove(MediaScope.setKey("plex_libraries", to))
                prefs[MediaScope.setKey("emby_libraries", from)]?.let { prefs[MediaScope.setKey("emby_libraries", to)] = it }
                    ?: prefs.remove(MediaScope.setKey("emby_libraries", to))
                prefs.remove(MediaScope.stringKey("plex_pending_reports", to))
                prefs[Keys(to).changed] = now()
            }
        }
    }

    /** A random id for this install, created on first use. Plex ties sign-ins to it. */
    suspend fun clientId(): String {
        dataStore.data.first()[CLIENT_ID]?.let { return it }
        val fresh = UUID.randomUUID().toString()
        return dataStore.edit { if (it[CLIENT_ID] == null) it[CLIENT_ID] = fresh }[CLIENT_ID] ?: fresh
    }

    suspend fun signIn(token: String, accountName: String, hasPass: Boolean) {
        val k = Keys()
        dataStore.edit {
            it[k.token] = cipher.encrypt(token).orEmpty()
            it[k.accountName] = accountName
            it[k.accountPass] = hasPass
            it.remove(k.server)
            it.remove(k.libraries)
            it[k.changed] = now()
        }
    }

    /** Also used to refresh a server's addresses; the library choice stays for the same server. */
    suspend fun setServer(server: PlexServer) {
        val k = Keys()
        dataStore.edit {
            val previous = cipher.decrypt(it[k.server])?.let(PlexServerCodec::decode)
            if (previous?.id != server.id) {
                it.remove(k.libraries)
                it[k.changed] = now()
            }
            it[k.server] = cipher.encrypt(PlexServerCodec.encode(server)).orEmpty()
        }
    }

    /** Null shows all of them. */
    suspend fun setLibraries(keys: Set<String>?) {
        val k = Keys()
        dataStore.edit {
            if (keys == it[k.libraries]) return@edit
            if (keys == null) it.remove(k.libraries) else it[k.libraries] = keys
            it[k.changed] = now()
        }
    }

    /** Whether watching the playlist copy of a server title updates the server too. On by default. */
    val playlistWatch: Flow<Boolean> = dataStore.data.map { it[PLAYLIST_WATCH] != false }

    suspend fun reportsPlaylistWatch(): Boolean = playlistWatch.first()

    suspend fun setReportsPlaylistWatch(enabled: Boolean) {
        dataStore.edit { it[PLAYLIST_WATCH] = enabled }
    }

    /** Watch state still waiting to reach the server. */
    suspend fun pendingReports(): List<PendingReports.Report> =
        PendingReports.decode(dataStore.data.first()[Keys().pending])

    suspend fun updatePending(change: (List<PendingReports.Report>) -> List<PendingReports.Report>) {
        val key = Keys().pending
        dataStore.edit { it[key] = PendingReports.encode(change(PendingReports.decode(it[key]))) }
    }

    /** Keeps the install id, so signing in again does not list a second device. */
    suspend fun signOut() {
        val k = Keys()
        dataStore.edit {
            it.remove(k.token)
            it.remove(k.accountName)
            it.remove(k.accountPass)
            it.remove(k.server)
            it.remove(k.libraries)
            // Held reports for another server stay with it.
            val kept = PendingReports.decode(it[k.pending]).filterNot { r -> ServerRef.tagOf(r.ratingKey) == ServerRef.PLEX_TAG }
            if (kept.isEmpty()) it.remove(k.pending) else it[k.pending] = PendingReports.encode(kept)
            it[k.changed] = now()
        }
    }

    /** The keys of whoever is active now, read when an edit starts. */
    private class Keys(s: String = MediaScope.suffixNow()) {
        val pending = MediaScope.stringKey("plex_pending_reports", s)
        val token = MediaScope.stringKey("plex_token", s)
        val accountName = MediaScope.stringKey("plex_account_name", s)
        val accountPass = MediaScope.boolKey("plex_account_pass", s)
        val server = MediaScope.stringKey("plex_server", s)
        val libraries = MediaScope.setKey("plex_libraries", s)
        val changed = longPreferencesKey(CHANGED + s)
    }

    private companion object {
        val CLIENT_ID = stringPreferencesKey("client_id")
        val PLAYLIST_WATCH = booleanPreferencesKey("plex_playlist_watch")
        val PER_PROFILE = booleanPreferencesKey("plex_per_profile")
        const val CHANGED = "plex_account_changed"
        const val EMBY_CHANGED = "emby_account_changed"
    }
}
