package com.aeriotv.android.core.media.share

import android.util.Log
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.sync.DriveAppDataClient
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The media server setup in Google Drive, in a file of its own that older apps never open. The
 * Plex sign-in travels with it only when credential sync is on.
 */
@Singleton
class DriveMediaServers @Inject constructor(
    private val share: MediaServerShare,
    private val plex: MediaServerRepository,
) {
    /** [mayWrite] is false on a pull. A failure is logged and never fails the rest of the sync. */
    suspend fun sync(drive: DriveAppDataClient, token: String, credentials: Boolean, mayWrite: Boolean) {
        runCatching { run(drive, token, credentials, mayWrite) }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Log.w(TAG, "media server file not synced: ${it.javaClass.simpleName}")
        }
    }

    private suspend fun run(drive: DriveAppDataClient, token: String, credentials: Boolean, mayWrite: Boolean) {
        // Nothing set up here: a push has nothing to say, so it makes no request.
        if (mayWrite && share.current().isEmpty()) return
        val id = drive.listAll(token).firstOrNull { it.second == FILE }?.first
        // A file that is there but cannot be read is left alone.
        val body = if (id == null) null else drive.download(token, id) ?: return
        val remote = DriveMediaFile.decode(body)
        if (remote != null) share.receive(remote.data)

        val arriving = remote?.signIn
        if (credentials && arriving != null && plex.store.plex.first() == null &&
            !SharedSetup.isRemoved(share.current(), SharedSetup.PLEX)
        ) {
            plex.store.signIn(arriving.token, arriving.accountName, arriving.hasPass)
            share.applyWaiting()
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
        val next = DriveMediaFile.encode(DriveMediaFile(data, signIn))
        if (next != body) drive.upload(token, FILE, next).getOrThrow()
    }

    companion object {
        const val FILE = "media_servers.v1.json"
        private const val TAG = "DriveMediaServers"
    }
}
