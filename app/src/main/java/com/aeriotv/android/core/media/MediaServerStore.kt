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
import com.aeriotv.android.core.media.plex.PlexServer
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserServerCodec
import com.aeriotv.android.core.media.server.UserServerSetup
import com.aeriotv.android.core.media.server.UserSignIn
import com.aeriotv.android.core.media.plex.PlexServerCodec
import com.aeriotv.android.core.media.state.PendingReports
import com.aeriotv.android.core.security.CredentialCipher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

    val plex: Flow<PlexSetup?> = combine(dataStore.data, MediaScope.changes) { prefs, s -> readPlex(prefs, s) }.flowOn(Dispatchers.IO)

    private fun readPlex(prefs: Preferences, s: String): PlexSetup? {
        val token = cipher.decrypt(prefs[MediaScope.stringKey("plex_token", s)]) ?: return null
        return PlexSetup(
            accountToken = token,
            accountName = prefs[MediaScope.stringKey("plex_account_name", s)].orEmpty(),
            accountHasPass = prefs[MediaScope.boolKey("plex_account_pass", s)] == true,
            server = cipher.decrypt(prefs[MediaScope.stringKey("plex_server", s)])?.let(PlexServerCodec::decode),
            libraryKeys = prefs[MediaScope.setKey("plex_libraries", s)],
        )
    }

    /**
     * The server of [kind] signed in to, or null. Each kind of [ServerKind.USER_KINDS] has its own
     * keys, apart from Plex's and from what is shared between devices. Token and address are
     * encrypted at rest. The calls below that take a kind are for these; those without are Plex's.
     */
    fun account(kind: ServerKind): Flow<UserServerSetup?> =
        combine(dataStore.data, MediaScope.changes) { prefs, s -> readAccount(prefs, UserKeys(kind, s), kind) }.flowOn(Dispatchers.IO)

    /** Every server signed in to but Plex, by kind. */
    val accounts: Flow<Map<ServerKind, UserServerSetup>> = combine(dataStore.data, MediaScope.changes) { prefs, s ->
        buildMap { ServerKind.USER_KINDS.forEach { kind -> readAccount(prefs, UserKeys(kind, s), kind)?.let { put(kind, it) } } }
    }.flowOn(Dispatchers.IO)

    private fun readAccount(prefs: Preferences, k: UserKeys, kind: ServerKind): UserServerSetup? {
        val token = cipher.decrypt(prefs[k.token]) ?: return null
        return UserServerSetup(
            server = serverIn(prefs, k, kind) ?: return null,
            userId = prefs[k.userId] ?: return null,
            userName = prefs[k.userName].orEmpty(),
            token = token,
            libraryKeys = prefs[k.libraries],
        )
    }

    /** A kind's sign-in, null once signed out, and when it last changed (as [accountStamp]). */
    data class AccountState(val setup: UserServerSetup?, val changedAt: Long)

    /** The [AccountState] of every kind but Plex, from one read. A kind never signed in to is left out. */
    suspend fun accountStates(): Map<ServerKind, AccountState> = withContext(Dispatchers.IO) {
        val prefs = dataStore.data.first()
        buildMap {
            for (kind in ServerKind.USER_KINDS) {
                val k = UserKeys(kind)
                val state = AccountState(readAccount(prefs, k, kind), prefs[k.changed] ?: 0L)
                if (state.setup != null || state.changedAt > 0L) put(kind, state)
            }
        }
    }

    private fun serverIn(prefs: Preferences, k: UserKeys, kind: ServerKind): UserServer? =
        cipher.decrypt(prefs[k.server])?.let { UserServerCodec.decode(it, kind) }

    /** Keeps a sign-in to a server of [kind]: the token the server returned, never a password. */
    suspend fun signInTo(kind: ServerKind, server: UserServer, signIn: UserSignIn) {
        val k = UserKeys(kind)
        dataStore.edit {
            val previous = serverIn(it, k, kind)
            if (previous?.id != server.id) it.remove(k.libraries)
            if (isAnother(it, k, previous, server, signIn)) endAccount(it, kind, k.suffix)
            it[k.token] = cipher.encrypt(signIn.token).orEmpty()
            it[k.server] = cipher.encrypt(UserServerCodec.encode(server)).orEmpty()
            it[k.userId] = signIn.userId
            it[k.userName] = signIn.userName
            stamp(it, k.changed, CHANGED_HERE)
        }
        MediaScope.signInChanged()
    }

    /**
     * Takes another device's sign-in to a server of [kind] in one write: the sign-in, its libraries
     * and [stamp], the time of the change it came from (0 when not known, so any synced copy wins).
     */
    suspend fun adopt(kind: ServerKind, server: UserServer, signIn: UserSignIn, libraries: Set<String>?, stamp: Long) {
        val k = UserKeys(kind)
        dataStore.edit {
            val previous = serverIn(it, k, kind)
            if (isAnother(it, k, previous, server, signIn)) endAccount(it, kind, k.suffix)
            // Encrypting again gives new bytes: only a changed sign-in is written.
            if (cipher.decrypt(it[k.token]) != signIn.token) it[k.token] = cipher.encrypt(signIn.token).orEmpty()
            if (previous != server) it[k.server] = cipher.encrypt(UserServerCodec.encode(server)).orEmpty()
            it[k.userId] = signIn.userId
            it[k.userName] = signIn.userName
            if (libraries == null) it.remove(k.libraries) else it[k.libraries] = libraries
            it[k.changed] = stamp
        }
        MediaScope.signInChanged()
    }

    /** Null shows all of them. [at] as in [CHANGED_HERE]. */
    suspend fun setLibraries(kind: ServerKind, keys: Set<String>?, at: Long? = CHANGED_HERE) {
        val k = UserKeys(kind)
        dataStore.edit {
            if (keys == it[k.libraries]) return@edit
            if (keys == null) it.remove(k.libraries) else it[k.libraries] = keys
            stamp(it, k.changed, at)
        }
    }

    /** When this profile's sign-in to [kind], its server, libraries or request session last changed (Unix seconds, 0 never). */
    suspend fun accountStamp(kind: ServerKind): Long = dataStore.data.first()[UserKeys(kind).changed] ?: 0L

    suspend fun setAccountStamp(kind: ServerKind, seconds: Long) {
        val key = UserKeys(kind).changed
        dataStore.edit { it[key] = seconds }
    }

    /** Something the sign-in to [kind] carries changed outside the store (the request session): send it again. */
    suspend fun touchAccount(kind: ServerKind) {
        val key = UserKeys(kind).changed
        dataStore.edit { stamp(it, key, CHANGED_HERE) }
    }

    /** Forgets the sign-in to [kind] and its held reports; every other server's are untouched. [at] as in [CHANGED_HERE]. */
    suspend fun signOut(kind: ServerKind, at: Long? = CHANGED_HERE) {
        val k = UserKeys(kind)
        dataStore.edit {
            listOf(k.token, k.server, k.userId, k.userName).forEach(it::remove)
            it.remove(k.libraries)
            endAccount(it, kind, k.suffix)
            stamp(it, k.changed, at)
        }
        MediaScope.signInChanged()
    }

    /** Whether [signIn] is not the account signed in now. A new token for the same user is the same account. */
    private fun isAnother(prefs: Preferences, k: UserKeys, previous: UserServer?, server: UserServer, signIn: UserSignIn) =
        prefs[k.userId] != signIn.userId || (previous != null && previous.id != server.id)

    /**
     * The sign-in to [kind] kept under [suffix] is over. Held reports belong to the account that made
     * them, so they go; one still on its way is not held any more either ([MediaScope.Account]). Call
     * it inside the write that ends the sign-in, or a report that fails in between is held for the next account.
     */
    private fun endAccount(prefs: androidx.datastore.preferences.core.MutablePreferences, kind: ServerKind, suffix: String) {
        MediaScope.accountEnded(kind, suffix)
        val key = Keys(suffix).pending
        val all = PendingReports.decode(prefs[key])
        val kept = all.filterNot { r -> ServerRef.kindOf(r.ratingKey) == kind }
        if (kept.isEmpty()) prefs.remove(key) else if (kept.size != all.size) prefs[key] = PendingReports.encode(kept)
    }

    /** The stored keys of [kind]: "emby_token" and so on. Stored: never change a name. */
    private class UserKeys(kind: ServerKind, s: String = MediaScope.suffixNow()) {
        val suffix = s

        init { require(kind != ServerKind.PLEX) { "Plex keeps its own keys" } }

        val token = MediaScope.stringKey("${kind.id}_token", s)
        val server = MediaScope.stringKey("${kind.id}_server", s)
        val userId = MediaScope.stringKey("${kind.id}_user_id", s)
        val userName = MediaScope.stringKey("${kind.id}_user_name", s)
        val libraries = MediaScope.setKey("${kind.id}_libraries", s)
        val changed = longPreferencesKey(changedName(kind) + s)
    }

    /** When this profile's sign-in, server or libraries last changed (Unix seconds, 0 never). */
    suspend fun accountStamp(): Long = dataStore.data.first()[Keys().changed] ?: 0L

    suspend fun setAccountStamp(seconds: Long) {
        val key = Keys().changed
        dataStore.edit { it[key] = seconds }
    }

    /** Moves when any profile's Plex sign-in, server or libraries change. */
    val accountStamps: Flow<String> = stamps(listOf(CHANGED))

    /** Moves when any profile's sign-in to a server other than Plex, its libraries or request session change. */
    val userAccountStamps: Flow<String> = stamps(ServerKind.USER_KINDS.map(::changedName))

    private fun stamps(prefixes: List<String>): Flow<String> = dataStore.data
        .map { prefs -> prefs.asMap().filterKeys { key -> prefixes.any(key.name::startsWith) }.map { "${it.key.name}=${it.value}" }.sorted().joinToString() }
        .distinctUntilChanged()

    private fun now() = clock() / 1000

    /**
     * Writes when a sign-in changed: the person's own change is now ([CHANGED_HERE]), and always later
     * than the change it replaces, which may carry another device's faster clock. A change that came
     * from another device keeps that device's time; null leaves the time as it is.
     */
    private fun stamp(prefs: androidx.datastore.preferences.core.MutablePreferences, key: Preferences.Key<Long>, at: Long?) {
        when (at) {
            null -> Unit
            CHANGED_HERE -> {
                val before = prefs[key] ?: 0L
                prefs[key] = if (before > now()) before + 1 else now()
            }
            else -> prefs[key] = at
        }
    }

    /**
     * Whether a sign-in is stored that cannot be read this moment (the device's key store is not ready).
     * That is not a sign-out, so nothing read for it is thrown away.
     */
    suspend fun signInUnreadable(): Boolean = withContext(Dispatchers.IO) {
        val prefs = dataStore.data.first()
        (listOf(Keys().token) + ServerKind.USER_KINDS.map { UserKeys(it).token })
            .any { key -> prefs[key].let { it != null && cipher.decrypt(it) == null } }
    }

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
            // Every server's sign-in travels with Plex's: held reports in the target are dropped for all.
            val names = listOf("plex_token", "plex_account_name", "plex_server") +
                ServerKind.USER_KINDS.flatMap { k -> listOf("token", "server", "user_id", "user_name").map { "${k.id}_$it" } }
            for (id in profileIds) {
                val to = MediaScope.suffix(perProfile = true, token = id)
                if (to == from) continue
                names.forEach { n ->
                    val value = prefs[MediaScope.stringKey(n, from)]
                    if (value != null) prefs[MediaScope.stringKey(n, to)] = value else prefs.remove(MediaScope.stringKey(n, to))
                }
                prefs[MediaScope.boolKey("plex_account_pass", to)] = prefs[MediaScope.boolKey("plex_account_pass", from)] == true
                for (kind in ServerKind.entries) {
                    val name = "${kind.id}_libraries"
                    prefs[MediaScope.setKey(name, from)]?.let { prefs[MediaScope.setKey(name, to)] = it }
                        ?: prefs.remove(MediaScope.setKey(name, to))
                }
                ServerKind.entries.forEach { endAccount(prefs, it, to) }
                stamp(prefs, Keys(to).changed, CHANGED_HERE)
                // The other servers were copied too: without a time of their own they would never be sent.
                for (kind in ServerKind.USER_KINDS) {
                    if (prefs[UserKeys(kind, from).token] != null || prefs[UserKeys(kind, to).changed] != null) {
                        stamp(prefs, UserKeys(kind, to).changed, CHANGED_HERE)
                    }
                }
            }
        }
        MediaScope.signInChanged()
    }

    /** A random id for this install, created on first use. Plex ties sign-ins to it. */
    suspend fun clientId(): String {
        dataStore.data.first()[CLIENT_ID]?.let { return it }
        val fresh = UUID.randomUUID().toString()
        return dataStore.edit { if (it[CLIENT_ID] == null) it[CLIENT_ID] = fresh }[CLIENT_ID] ?: fresh
    }

    /** [at] as in [CHANGED_HERE]. */
    suspend fun signIn(token: String, accountName: String, hasPass: Boolean, at: Long? = CHANGED_HERE) {
        val k = Keys()
        dataStore.edit {
            // Plex says nothing here about whose token it is: another token counts as another account.
            if (cipher.decrypt(it[k.token]) != token) endAccount(it, ServerKind.PLEX, k.suffix)
            it[k.token] = cipher.encrypt(token).orEmpty()
            it[k.accountName] = accountName
            it[k.accountPass] = hasPass
            it.remove(k.server)
            it.remove(k.libraries)
            stamp(it, k.changed, at)
        }
        MediaScope.signInChanged()
    }

    /**
     * New addresses for the server picked, found with [accountToken] for the account kept under [suffix].
     * Finding them takes a while and [server] carries that account's access, so it is kept only while the
     * same account still has the same server. False when it was not.
     */
    suspend fun refreshServer(server: PlexServer, accountToken: String, suffix: String): Boolean {
        val k = Keys(suffix)
        var kept = false
        dataStore.edit {
            kept = cipher.decrypt(it[k.token]) == accountToken &&
                cipher.decrypt(it[k.server])?.let(PlexServerCodec::decode)?.id == server.id
            if (kept) it[k.server] = cipher.encrypt(PlexServerCodec.encode(server)).orEmpty()
        }
        return kept
    }

    /** The server picked. The library choice stays for the same server; for new addresses use [refreshServer]. */
    suspend fun setServer(server: PlexServer, at: Long? = CHANGED_HERE) {
        putServer(server, at, accountToken = null)
    }

    /**
     * [setServer] for a server that was looked up with [accountToken], which takes a while: kept only
     * while that account is still the one signed in. False when it was not.
     */
    suspend fun takeServer(server: PlexServer, accountToken: String, at: Long?): Boolean = putServer(server, at, accountToken)

    private suspend fun putServer(server: PlexServer, at: Long?, accountToken: String?): Boolean {
        val k = Keys()
        var another = false
        var kept = true
        dataStore.edit {
            kept = accountToken == null || cipher.decrypt(it[k.token]) == accountToken
            if (!kept) return@edit
            val previous = cipher.decrypt(it[k.server])?.let(PlexServerCodec::decode)
            another = previous?.id != server.id
            if (another) {
                // A title's number on the last server is another title on this one.
                endAccount(it, ServerKind.PLEX, k.suffix)
                it.remove(k.libraries)
                stamp(it, k.changed, at)
            }
            it[k.server] = cipher.encrypt(PlexServerCodec.encode(server)).orEmpty()
        }
        if (another) MediaScope.signInChanged()
        return kept
    }

    /** Null shows all of them. */
    suspend fun setLibraries(keys: Set<String>?, at: Long? = CHANGED_HERE) {
        val k = Keys()
        dataStore.edit {
            if (keys == it[k.libraries]) return@edit
            if (keys == null) it.remove(k.libraries) else it[k.libraries] = keys
            stamp(it, k.changed, at)
        }
    }

    /** Whether watching the playlist copy of a server title updates the server too. On by default. */
    val playlistWatch: Flow<Boolean> = dataStore.data.map { it[PLAYLIST_WATCH] != false }

    suspend fun reportsPlaylistWatch(): Boolean = playlistWatch.first()

    suspend fun setReportsPlaylistWatch(enabled: Boolean) {
        dataStore.edit { it[PLAYLIST_WATCH] = enabled }
    }

    /** Watch state still waiting to reach the server, for the account kept under [suffix] ([MediaScope.suffixNow]). */
    suspend fun pendingReports(suffix: String = MediaScope.suffixNow()): List<PendingReports.Report> =
        PendingReports.decode(dataStore.data.first()[Keys(suffix).pending])

    /** The id of the server tagged [tag] that the account kept under [suffix] is signed in to, or null. */
    suspend fun serverIdOf(tag: String, suffix: String): String? = withContext(Dispatchers.IO) {
        val prefs = dataStore.data.first()
        if (tag == ServerRef.PLEX_TAG) return@withContext readPlex(prefs, suffix)?.server?.id
        // The others are filed under their tag, as their setup is.
        tag.takeIf { ServerKind.USER_KINDS.any { kind -> readAccount(prefs, UserKeys(kind, suffix), kind)?.let { kind.tag(it.server.id) } == tag } }
    }

    suspend fun updatePending(
        change: (List<PendingReports.Report>) -> List<PendingReports.Report>,
        suffix: String = MediaScope.suffixNow(),
    ) {
        val key = Keys(suffix).pending
        dataStore.edit { it[key] = PendingReports.encode(change(PendingReports.decode(it[key]))) }
    }

    /** Keeps the install id, so signing in again does not list a second device. */
    suspend fun signOut(at: Long? = CHANGED_HERE) {
        val k = Keys()
        dataStore.edit {
            it.remove(k.token)
            it.remove(k.accountName)
            it.remove(k.accountPass)
            it.remove(k.server)
            it.remove(k.libraries)
            endAccount(it, ServerKind.PLEX, k.suffix)
            stamp(it, k.changed, at)
        }
        MediaScope.signInChanged()
    }

    /** The keys of whoever is active now, read when an edit starts. */
    private class Keys(s: String = MediaScope.suffixNow()) {
        val suffix = s
        val pending = MediaScope.stringKey("plex_pending_reports", s)
        val token = MediaScope.stringKey("plex_token", s)
        val accountName = MediaScope.stringKey("plex_account_name", s)
        val accountPass = MediaScope.boolKey("plex_account_pass", s)
        val server = MediaScope.stringKey("plex_server", s)
        val libraries = MediaScope.setKey("plex_libraries", s)
        val changed = longPreferencesKey(CHANGED + s)
    }

    /** Seals text kept beside the sign-ins, such as the shared setup, which holds a server address. */
    internal fun seal(text: String): String = cipher.encrypt(text).orEmpty()

    /** Reads what [seal] wrote, and text written before it was sealed. Null when it cannot be read now. */
    internal fun open(text: String?): String? = cipher.decrypt(text)

    companion object {
        /**
         * For the `at` of a change: the person made it here, now. Another device's change passes its own
         * time instead, or null to leave the time alone, so taking one in never looks like a newer change.
         */
        const val CHANGED_HERE = -1L

        private val CLIENT_ID = stringPreferencesKey("client_id")
        private val PLAYLIST_WATCH = booleanPreferencesKey("plex_playlist_watch")
        private val PER_PROFILE = booleanPreferencesKey("plex_per_profile")
        private const val CHANGED = "plex_account_changed"
        private fun changedName(kind: ServerKind) = "${kind.id}_account_changed"
    }
}
