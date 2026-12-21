package com.aeriotv.android.core.media.share

import com.aeriotv.android.core.profiles.ProfileScope
import android.util.Log
import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.sync.DriveAppDataClient
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The media server setup in Google Drive, in a file of its own that older apps never open. With
 * credential sync on, the Plex sign-in travels in it and other servers' sign-ins in
 * [DriveAccountsFile], for the default profile only.
 */
@Singleton
class DriveMediaServers @Inject constructor(
    private val share: MediaServerShare,
    private val plex: MediaServerRepository,
    private val others: UserAccountSync,
) {
    /** [mayWrite] is false on a pull. A failure is logged and never fails the rest of the sync. */
    suspend fun sync(drive: DriveAppDataClient, token: String, credentials: Boolean, mayWrite: Boolean) {
        runCatching { run(drive, token, credentials, mayWrite) }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Log.w(TAG, "media server file not synced: ${it.javaClass.simpleName}")
        }
    }

    private suspend fun run(drive: DriveAppDataClient, token: String, credentials: Boolean, mayWrite: Boolean) {
        // The files are the default profile's. While another profile's own account is in use, reading or
        // writing them would mix the two, so they wait. The active profile decides, not this sync's.
        if (MediaScope.suffix(MediaScope.perProfile.value, ProfileScope.token.value).isNotEmpty()) return
        // Nothing set up here: a push has nothing to say, so it makes no request.
        if (mayWrite && share.current().isEmpty()) return
        val files = drive.listAll(token)
        val id = files.firstOrNull { it.second == FILE }?.first
        // A file that is there but cannot be read is left alone.
        val body = if (id == null) null else drive.download(token, id) ?: return
        val remote = DriveMediaFile.decode(body)
        if (remote != null) share.receive(remote.data)

        val arriving = remote?.signIn
        if (credentials && arriving != null && plex.store.plex.first() == null &&
            !SharedSetup.isRemoved(share.current(), SharedSetup.PLEX)
        ) {
            // The file holds no time: kept as oldest, so any synced copy of the sign-in wins.
            plex.store.signIn(arriving.token, arriving.accountName, arriving.hasPass, at = 0L)
            share.applyWaiting(ServerKind.PLEX)
        }
        // Other servers' sign-ins: only with credential sync on, and only the default profile's.
        val accounts = credentials
        val accountsId = if (accounts) files.firstOrNull { it.second == DriveAccountsFile.FILE }?.first else null
        val accountsBody = if (accountsId == null) null else drive.download(token, accountsId)
        val accountsRemote = DriveAccountsFile.decode(accountsBody)
        val arrivingAccounts = accountsRemote?.accounts.orEmpty()
        for ((kind, account) in arrivingAccounts) {
            if (plex.store.account(kind).first() != null) continue
            if (SharedSetup.isRemoved(share.current(), SharedSetup.part(kind))) continue
            others.takeFromDrive(kind, account)
            share.requestServerWaiting(kind)
            others.takeSeerrSession(kind, account)
        }
        if (!mayWrite) return

        val data = share.current()
        val mine = plex.store.plex.first()
        val signIn = when {
            SharedSetup.isRemoved(data, SharedSetup.PLEX) -> null
            credentials && mine != null -> DriveMediaFile.SignIn(mine.accountToken, mine.accountName, mine.accountHasPass)
            // Credential sync off here: leave what another device put there.
            else -> arriving
        }
        val next = DriveMediaFile.encode(DriveMediaFile(data, signIn, remote?.extra ?: JsonObject(emptyMap())))
        if (!sameJson(body, next)) drive.upload(token, FILE, next).getOrThrow()

        // An unreadable accounts file is left alone, like the setup file.
        if (!accounts || (accountsId != null && accountsBody == null)) return
        val signIns = buildMap {
            for (kind in ServerKind.USER_KINDS) {
                if (SharedSetup.isRemoved(data, SharedSetup.part(kind))) continue
                (others.signedIn(kind) ?: arrivingAccounts[kind])?.let { put(kind, it) }
            }
        }
        if (accountsBody == null && signIns.isEmpty()) return
        val nextAccounts = DriveAccountsFile.encode(DriveAccountsFile(signIns, accountsRemote?.extra ?: JsonObject(emptyMap())))
        if (!sameJson(accountsBody, nextAccounts)) drive.upload(token, DriveAccountsFile.FILE, nextAccounts).getOrThrow()
    }

    /** Compared as JSON, so another app's key order or spacing is no change. */
    private fun sameJson(body: String?, next: String) =
        body != null && runCatching { Json.parseToJsonElement(body) == Json.parseToJsonElement(next) }.getOrDefault(false)

    companion object {
        const val FILE = "media_servers.v1.json"
        private const val TAG = "DriveMediaServers"
    }
}
