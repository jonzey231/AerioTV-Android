package com.aeriotv.android.core.media

import kotlinx.coroutines.flow.update
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.profiles.ProfileScope
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull

/**
 * Whose media server sign-in is in use. Off, every AerioTV profile shares the one sign-in, which is
 * the default profile's. On, each non-default profile has its own, kept under its own keys, and the
 * default profile keeps the keys it always had, so turning this on moves nothing.
 */
object MediaScope {
    private val _perProfile = MutableStateFlow(false)

    /** Mirrors the setting; set by [MediaServerStore] when it is read or changed. */
    val perProfile: StateFlow<Boolean> = _perProfile

    /** False until the setting has been read once, so no store answers for the wrong profile first. */
    private val loaded = MutableStateFlow(false)

    fun setPerProfile(on: Boolean) {
        _perProfile.value = on
        loaded.value = true
    }

    /** Back to "not read yet", for tests that build a store from nothing. */
    @androidx.annotation.VisibleForTesting
    internal fun resetForTest() {
        _perProfile.value = false
        loaded.value = false
        ended.value = emptyMap()
    }

    /** The key suffix for [token] ("" for the default profile): none unless each profile has its own. */
    fun suffix(perProfile: Boolean, token: String): String =
        if (perProfile && token.isNotEmpty()) "@prof:$token" else ""

    /** The suffix for whoever is asking now. */
    fun suffixNow(): String = suffix(_perProfile.value, ProfileScope.current())

    private val signIns = MutableStateFlow(0)

    /** Someone signed in or out, or picked another server: what was read for the last account is not this one's. */
    fun signInChanged() = signIns.update { it + 1 }

    /**
     * Names whose sign-ins are in use, and changes with the active profile, the "own accounts" setting
     * and every sign-in. Anything kept in memory for an account is kept under this and dropped when it moves.
     */
    fun ownerNow(): String = "${suffixNow()}#${signIns.value}"

    /** [ownerNow] as it changes. */
    val owner: Flow<String> =
        combine(_perProfile, ProfileScope.token, signIns) { on, token, n -> "${suffix(on, token)}#$n" }.distinctUntilChanged()

    /** Emits again whenever the setting or the active profile changes, so a store re-reads its own keys. */
    val changes: Flow<String> =
        combine(_perProfile, ProfileScope.token, loaded) { on, token, ready -> if (ready) suffix(on, token) else null }
            .filterNotNull()
            .distinctUntilChanged()

    /** Who is watching, and with whose sign-ins. Unlike [ownerNow] it also moves when profiles share an account. */
    fun viewerNow(): String = "${suffixNow()}|${ProfileScope.current()}"

    /** Emits again when [viewerNow] changes: what one profile watched is not another's to see. */
    val viewer: Flow<String> = combine(changes, ProfileScope.token) { suffix, token -> "$suffix|$token" }.distinctUntilChanged()

    fun stringKey(base: String, suffix: String = suffixNow()) = stringPreferencesKey(base + suffix)
    fun boolKey(base: String, suffix: String = suffixNow()) = booleanPreferencesKey(base + suffix)
    fun setKey(base: String, suffix: String = suffixNow()) = stringSetPreferencesKey(base + suffix)

    /** How often the sign-in to each kind of server ended, by the kind's id and the key suffix it is kept under. */
    private val ended = MutableStateFlow<Map<String, Int>>(emptyMap())

    /**
     * The sign-in to [kind] kept under [suffix] ends: signed out, or another account or server in its
     * place. Called by [MediaServerStore] inside the write that ends it, so a later write can tell.
     */
    internal fun accountEnded(kind: ServerKind, suffix: String) =
        ended.update { it + (kind.id + suffix to (it[kind.id + suffix] ?: 0) + 1) }

    /**
     * Whose sign-ins are in use at one moment. A watch report keeps the one it was made with: [suffix]
     * says where that account's things are kept, [isSignedIn] whether it is still the account there.
     */
    class Account internal constructor(val suffix: String, private val before: Map<String, Int>) {
        /** False once this account's sign-in to [kind] has ended, even if the same person signed in again. */
        fun isSignedIn(kind: ServerKind?): Boolean =
            kind == null || ended.value[kind.id + suffix] == before[kind.id + suffix]
    }

    /** Emits when any sign-in ends. Unlike [owner] it stays still for a new token or library choice of the same account. */
    val accountEnds: Flow<Any> = ended

    /** The account in use now, to keep with something that is sent later. */
    fun accountNow(): Account = Account(suffixNow(), ended.value)

    /** Whether the signed-in account is this profile's own, so its watching may be reported to it. */
    fun reportsForCurrent(): Boolean = ProfileScope.current().isEmpty() || _perProfile.value
}
