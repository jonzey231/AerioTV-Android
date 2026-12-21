package com.aeriotv.android.core.media.share

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.UserServerSetup
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.preferences.AppPreferences
import com.aeriotv.android.core.sync.DriveSyncWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

private val Context.shareDataStore: DataStore<Preferences> by preferencesDataStore(name = "aerio_media_share")

/**
 * This device's side of [SharedSetup]: records what the person changes here and brings the device
 * in line with what arrives from another one. Arriving settings never sign anyone in: with no Plex
 * sign-in they wait, and settings says "Sign in to finish". Sign-ins travel only as their own
 * account parts ([PlexAccountPart], [UserAccountPart]).
 */
@Singleton
class MediaServerShare internal constructor(
    private val context: Context,
    private val dataStore: DataStore<Preferences>,
    private val plex: MediaServerRepository,
    private val library: MediaServerLibrary,
    private val seerr: SeerrRepository,
    private val preferences: AppPreferences,
    private val account: PlexAccountSync,
    private val others: UserAccountSync,
    private val clock: () -> Long,
    private val pushToDrive: (Context) -> Unit,
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        plex: MediaServerRepository,
        library: MediaServerLibrary,
        seerr: SeerrRepository,
        preferences: AppPreferences,
        account: PlexAccountSync,
        others: UserAccountSync,
    ) : this(
        context, context.shareDataStore, plex, library, seerr, preferences, account, others,
        System::currentTimeMillis, { DriveSyncWorker.enqueueOneShotPush(it) },
    )

    private val lock = Mutex()

    /** Changes when anything Dispatcharr Sync sends changes. */
    val syncSource: Flow<Pair<String?, String>>
        get() = combine(document, plex.store.accountStamps) { doc, stamps -> doc to stamps }

    /**
     * What a profile sends through Dispatcharr Sync over [base], the server's copy: its own Plex
     * sign-in, and for the default profile the shared setup too. Null when there is nothing.
     */
    suspend fun outgoing(base: JsonObject?, isBase: Boolean): JsonObject? {
        var doc = base ?: JsonObject(emptyMap())
        if (isBase) doc = SharedSetup.merge(doc, current())
        account.outgoing(isBase)?.let { doc = SharedSetup.with(doc, PlexAccountPart.PART, it) }
        return doc.takeIf { it.isNotEmpty() }
    }

    /** Changes when a sign-in the `mediaServerAccounts` category carries changes. */
    val accountsSource: Flow<String> get() = plex.store.userAccountStamps

    /**
     * What a profile sends in the `mediaServerAccounts` category over [base]: its own sign-ins to
     * servers other than Plex. Null when there is nothing.
     */
    suspend fun accountsOutgoing(base: JsonObject?, isBase: Boolean): JsonObject? {
        var doc = base ?: JsonObject(emptyMap())
        for ((kind, part) in others.outgoing(isBase)) doc = SharedSetup.with(doc, UserAccountPart.part(kind), part)
        return doc.takeIf { it.isNotEmpty() }
    }

    /** Takes in a profile's `mediaServerAccounts` data. True when this device should send its own back. */
    suspend fun receiveAccounts(remote: JsonObject, isBase: Boolean): Boolean {
        val separateOff = SharedSetup.flagOf(stored(), SharedSetup.PER_PROFILE) == false
        val (sent, missing) = ServerKind.USER_KINDS.partition { UserAccountPart.of(remote, it) != null }
        // A kind signed in to or out of here that the other side has never heard of is sent back.
        var sendBack = missing.isNotEmpty() && others.outgoing(isBase).keys.any { it in missing }
        for (kind in sent) {
            val part = UserAccountPart.of(remote, kind) ?: continue
            val result = others.receive(kind, part, isBase, separateOff)
            // The setup part is the default profile's and the libraries came with the sign-in: only
            // the request server signed in to with this kind waits for it.
            if (result.signedIn) requestServerWaiting(kind)
            UserAccountPart.account(part, kind)?.let { others.takeSeerrSession(kind, it) }
            if (result.localIsNewer) sendBack = true
        }
        return sendBack
    }

    /** Takes in a profile's data from Dispatcharr Sync. True when this device should send its own back. */
    suspend fun receiveSync(remote: JsonObject, isBase: Boolean): Boolean {
        val newer = isBase && receive(remote)
        val part = PlexAccountPart.of(remote) ?: return newer || (isBase && account.outgoing(true) != null)
        val result = account.receive(part, isBase, SharedSetup.flagOf(stored(), SharedSetup.PER_PROFILE) == false)
        // The request server signs in with the Plex account, so it waits for one.
        if (result.signedIn) lock.withLock { apply(stored(), setOf(SharedSetup.SEERR)) }
        return newer || result.localIsNewer
    }

    /** Whether each profile has its own account was switched here. */
    suspend fun perProfileChanged(on: Boolean) = record(SharedSetup.PER_PROFILE, SharedSetup.flag(on, now()))

    /** Changes when the shared setup changes, here or elsewhere. */
    val document: Flow<String?> = dataStore.data.map { it[DOC] }.distinctUntilChanged()

    private suspend fun stored(): JsonObject = decode(document.first())

    private suspend fun save(doc: JsonObject) {
        dataStore.edit { it[DOC] = doc.toString() }
    }

    /** What this device would send: what it has recorded, plus anything set up before this existed. */
    suspend fun current(): JsonObject {
        var doc = stored()
        val setup = plex.store.plex.first()
        val server = setup?.server
        if (server != null && SharedSetup.PLEX !in doc) {
            val here = SharedSetup.Plex(server.id, server.name, setup.libraryKeys)
            doc = SharedSetup.with(doc, SharedSetup.PLEX, SharedSetup.plex(here, 0))
        }
        for ((kind, other) in plex.store.accounts.first()) {
            val part = SharedSetup.part(kind)
            if (part !in doc) doc = SharedSetup.with(doc, part, SharedSetup.server(shared(other), 0))
        }
        val seerrSetup = seerr.store.setup.first()
        val url = seerrSetup?.baseUrl
        if (url != null && SharedSetup.SEERR !in doc) doc = SharedSetup.with(doc, SharedSetup.SEERR, SharedSetup.seerr(url, 0))
        val kind = seerrSetup?.serverKind
        if (kind != null && SharedSetup.SEERR_SIGN_IN !in doc) {
            doc = SharedSetup.with(doc, SharedSetup.SEERR_SIGN_IN, SharedSetup.seerrSignIn(kind, 0))
        }
        if (SharedSetup.PER_PROFILE !in doc && plex.store.perProfile.first()) {
            doc = SharedSetup.with(doc, SharedSetup.PER_PROFILE, SharedSetup.flag(true, 0))
        }
        return doc
    }

    /** The server or its libraries were picked here. */
    suspend fun plexChanged() {
        // A profile with its own account sends it with that account, not to everyone.
        if (ownAccount()) return
        val setup = plex.store.plex.first() ?: return
        val server = setup.server ?: return
        record(SharedSetup.PLEX, SharedSetup.plex(SharedSetup.Plex(server.id, server.name, setup.libraryKeys), now()))
    }

    suspend fun plexRemoved() {
        if (!ownAccount()) record(SharedSetup.PLEX, SharedSetup.removed(now()))
    }

    private fun shared(setup: UserServerSetup) = SharedSetup.Server(setup.server.id, setup.server.name, setup.libraryKeys)

    /** The server of [kind] (not Plex) or its libraries were picked here, or it was signed in to. */
    suspend fun serverChanged(kind: ServerKind) {
        // A profile with its own account sends it with that account, not to everyone.
        if (ownAccount()) return
        val setup = plex.store.account(kind).first() ?: return
        record(SharedSetup.part(kind), SharedSetup.server(shared(setup), now()))
    }

    suspend fun serverRemoved(kind: ServerKind) {
        if (!ownAccount()) record(SharedSetup.part(kind), SharedSetup.removed(now()))
    }

    suspend fun seerrChanged() {
        val setup = seerr.store.setup.first() ?: return
        val at = now()
        // A profile with its own account keeps its request server to itself, as it does its servers.
        if (!ownAccount()) {
            record(
                listOfNotNull(
                    SharedSetup.SEERR to SharedSetup.seerr(setup.baseUrl, at),
                    setup.serverKind?.let { SharedSetup.SEERR_SIGN_IN to SharedSetup.seerrSignIn(it, at) },
                ),
            )
        }
        // A request session signed in to with another server than Plex travels with that sign-in.
        val kind = setup.serverKind?.let(ServerKind::ofLabel)?.takeIf { it != ServerKind.PLEX } ?: return
        if (plex.store.account(kind).first() != null) plex.store.touchAccount(kind)
    }

    suspend fun seerrRemoved() {
        if (!ownAccount()) record(SharedSetup.SEERR, SharedSetup.removed(now()))
    }

    private fun ownAccount() = MediaScope.suffixNow().isNotEmpty()

    private suspend fun record(part: String, value: JsonObject) = record(listOf(part to value))

    private suspend fun record(parts: List<Pair<String, JsonObject>>) {
        lock.withLock { save(parts.fold(current()) { doc, (part, value) -> SharedSetup.with(doc, part, value) }) }
        // Dispatcharr Sync watches the document; Google Drive is told.
        if (preferences.syncMasterEnabled.first()) pushToDrive(context)
    }

    /**
     * Takes in a document from another device and applies the parts that changed. Returns true when
     * this device holds something newer than [remote], which should then be sent back.
     */
    suspend fun receive(remote: JsonObject): Boolean = lock.withLock {
        val before = current()
        // A sign-in is never kept here: this document also goes to Google Drive.
        val arriving = JsonObject(remote - PlexAccountPart.PART - ServerKind.USER_KINDS.map(UserAccountPart::part).toSet())
        val merged = SharedSetup.merge(before, arriving)
        if (stored() != merged) save(merged)
        val changed = merged.keys.filter { merged[it] != before[it] }.toSet()
        if (changed.isNotEmpty()) apply(merged, changed)
        merged != arriving
    }

    /**
     * After signing in here: take up what was waiting for it. With [kind], only what that server's
     * sign-in unlocks: its own setup, and the request server when it signs in with that server.
     */
    suspend fun applyWaiting(kind: ServerKind? = null) = lock.withLock {
        val doc = stored()
        val seerrKind = SharedSetup.seerrKindOf(doc) ?: ServerKind.PLEX.label
        val parts = if (kind == null) {
            ServerKind.entries.map(SharedSetup::part) + SharedSetup.SEERR
        } else {
            listOfNotNull(SharedSetup.part(kind), SharedSetup.SEERR.takeIf { seerrKind == kind.label })
        }
        // A removal recorded before this sign-in has nothing to do with it.
        apply(doc, parts.filterNot { SharedSetup.isRemoved(doc, it) }.toSet())
    }

    /** After a sign-in arrived from another device: the request server, if it signs in with [kind]. */
    suspend fun requestServerWaiting(kind: ServerKind) = lock.withLock {
        val doc = stored()
        if (SharedSetup.seerrKindOf(doc) == kind.label && !SharedSetup.isRemoved(doc, SharedSetup.SEERR)) {
            apply(doc, setOf(SharedSetup.SEERR))
        }
    }

    private suspend fun apply(doc: JsonObject, parts: Set<String>) {
        runCatching {
            if (SharedSetup.PER_PROFILE in parts) {
                SharedSetup.flagOf(doc, SharedSetup.PER_PROFILE)?.let { plex.store.setPerProfile(it) }
            }
            if (SharedSetup.PLEX in parts) applyPlex(doc)
            ServerKind.USER_KINDS.forEach { if (SharedSetup.part(it) in parts) applyServer(it, doc) }
            if (SharedSetup.SEERR in parts || SharedSetup.SEERR_SIGN_IN in parts) applySeerr(doc)
            // "Notify Me When Ready" and playlist reporting stay per device: a document from an
            // older build may still carry them, and they are kept but not applied.
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Log.w(TAG, "shared setup not applied: ${it.javaClass.simpleName}")
        }
    }

    private suspend fun applyPlex(doc: JsonObject) {
        val setup = plex.store.plex.first() ?: return
        if (SharedSetup.isRemoved(doc, SharedSetup.PLEX)) {
            // A request server signed in to with another server stays.
            if (seerr.store.setup.first()?.viaPlex != false) seerr.disconnect()
            plex.signOut()
            library.clear()
            return
        }
        val wanted = SharedSetup.plexOf(doc) ?: return
        if (setup.server?.id != wanted.serverId) {
            // Only a server this account can see is taken.
            val server = plex.client().servers(setup.accountToken)?.firstOrNull { it.id == wanted.serverId } ?: return
            plex.store.setServer(server)
        }
        plex.store.setLibraries(wanted.libraries)
    }

    /** The kind of server the request server was signed in to with; null when none or not known. */
    private suspend fun requestsVia(): ServerKind? = seerr.store.setup.first()?.serverKind?.let(ServerKind::ofLabel)

    /** Only the libraries of the same server are taken; the sign-in comes as [UserAccountPart]. */
    private suspend fun applyServer(kind: ServerKind, doc: JsonObject) {
        val setup = plex.store.account(kind).first() ?: return
        if (SharedSetup.isRemoved(doc, SharedSetup.part(kind))) {
            if (requestsVia() == kind) seerr.disconnect()
            plex.signOut(kind)
            return
        }
        val wanted = SharedSetup.serverOf(doc, kind) ?: return
        if (setup.server.id == wanted.serverId) plex.store.setLibraries(kind, wanted.libraries)
    }

    private suspend fun applySeerr(doc: JsonObject) {
        val here = seerr.store.setup.first()
        if (SharedSetup.isRemoved(doc, SharedSetup.SEERR)) {
            if (here != null) seerr.disconnect()
            return
        }
        val url = SharedSetup.seerrUrl(doc) ?: return
        val said = SharedSetup.seerrKindOf(doc)
        // The same address may have moved to another server; written before kinds, it says nothing.
        if (here?.baseUrl == url && (said == null || said == (here.serverKind ?: ServerKind.PLEX.label))) return
        // A kind this version does not know waits for an update: Plex would only be refused.
        val kind = if (said == null) ServerKind.PLEX else ServerKind.ofLabel(said) ?: return
        if (kind == ServerKind.PLEX) {
            if (plex.store.plex.first() != null) seerr.connect(url)
        } else if (plex.store.account(kind).first() != null) {
            // The address is kept and the session comes with that server's sign-in, else its
            // password is asked for once. Plex is never tried.
            seerr.adopt(kind, url)
        }
    }

    private fun decode(text: String?): JsonObject =
        text?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: JsonObject(emptyMap())

    private fun now() = clock() / 1000

    private companion object {
        const val TAG = "MediaServerShare"
        val DOC = stringPreferencesKey("document")
    }
}
