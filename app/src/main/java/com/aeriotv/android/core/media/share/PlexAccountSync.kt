package com.aeriotv.android.core.media.share

import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the active profile's Plex sign-in in step with its Dispatcharr Sync data. The default
 * profile carries the shared sign-in; another profile carries one only while each has its own.
 * Both calls act on the profile that is active, which is the one a sync session runs for.
 */
@Singleton
class PlexAccountSync @Inject constructor(
    private val plex: MediaServerRepository,
    private val library: MediaServerLibrary,
) {
    private fun carries(isBase: Boolean) = isBase || MediaScope.perProfile.value

    /** This profile's part to send, or null when it has nothing to say. */
    suspend fun outgoing(isBase: Boolean): JsonObject? {
        if (!carries(isBase)) return null
        val at = plex.store.accountStamp()
        val setup = plex.store.plex.first()
        if (setup == null) return if (at > 0L) PlexAccountPart.encode(null, at) else null
        val account = PlexAccountPart.Account(
            setup.accountToken,
            setup.accountName,
            setup.accountHasPass,
            setup.server?.id,
            setup.libraryKeys,
        )
        return PlexAccountPart.encode(account, at)
    }

    /**
     * Takes in [part] from another device. [separateOff] is true when the person has turned the
     * separate accounts off, so another profile's sign-in is left alone. Returns true when this
     * device holds the newer change, and true in [signedIn] when a sign-in was taken.
     */
    suspend fun receive(part: JsonObject, isBase: Boolean, separateOff: Boolean): Result {
        if (!carries(isBase)) {
            // Only a sign-in from a device with separate accounts can be here.
            if (separateOff || PlexAccountPart.account(part) == null) return Result()
            plex.store.setPerProfile(true)
        }
        val scope = MediaScope.suffixNow()
        val localAt = plex.store.accountStamp()
        val here = plex.store.plex.first()
        val remoteAt = PlexAccountPart.changedAt(part)
        if (!PlexAccountPart.takes(remoteAt, localAt, here != null)) {
            return Result(localIsNewer = localAt > remoteAt)
        }
        val account = PlexAccountPart.account(part)
        if (account == null) {
            if (here == null || !PlexAccountPart.isRemoved(part)) return Result()
            plex.signOut(at = remoteAt)
            library.clear()
            return Result()
        }
        // The server's addresses are asked of Plex; without an answer the next pull tries again.
        val server = account.serverId?.let { id ->
            if (here?.server?.id == id && here.accountToken == account.token) {
                here.server
            } else {
                // No answer is not "no such server": the sign-in is tried again on the next pull.
                val servers = plex.client().servers(account.token) ?: return Result(unanswered = true)
                servers.firstOrNull { it.id == id } ?: return Result()
            }
        }
        // Plex may take a while: another profile may be active by now, and this is not its sign-in.
        if (MediaScope.suffixNow() != scope) return Result(unanswered = true)
        val changedAccount = here?.accountToken != account.token || here?.server?.id != server?.id
        if (changedAccount) {
            plex.signOut(at = null)
            plex.store.signIn(account.token, account.name, account.hasPass, at = null)
            server?.let { plex.store.setServer(it, at = null) }
            library.clear()
        }
        plex.store.setLibraries(account.libraries, at = null)
        plex.store.setAccountStamp(remoteAt)
        return Result(signedIn = true)
    }

    /** [unanswered]: Plex did not answer, so nothing was taken and it must be tried again. */
    data class Result(val localIsNewer: Boolean = false, val signedIn: Boolean = false, val unanswered: Boolean = false)
}
