package com.aeriotv.android.core.media.share

import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.sync.DriveAppDataClient
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The media server file in Google Drive, with a Drive held in memory. */
class DriveMediaServersTest {
    private lateinit var store: MediaServerStore
    private var doc = JsonObject(emptyMap())
    private val received = ArrayList<JsonObject>()
    private var appliedWaiting = 0
    private val share = mockk<MediaServerShare> {
        coEvery { current() } answers { doc }
        coEvery { receive(any()) } answers { received += firstArg<JsonObject>(); doc = SharedSetup.merge(doc, firstArg()); false }
        coEvery { applyWaiting() } answers { appliedWaiting++ }
    }
    private val repo = mockk<MediaServerRepository>()

    /** Drive: file name to body; a null body is a file that cannot be read. */
    private val files = LinkedHashMap<String, String?>()
    private val uploads = ArrayList<Pair<String, String>>()
    private var listCalls = 0
    private val drive = mockk<DriveAppDataClient> {
        coEvery { listAll(any()) } answers { listCalls++; files.keys.map { "id-$it" to it } }
        coEvery { download(any(), any()) } answers { files[secondArg<String>().removePrefix("id-")] }
        coEvery { upload(any(), any(), any()) } answers {
            uploads += secondArg<String>() to thirdArg<String>()
            files[secondArg()] = thirdArg()
            Result.success("id")
        }
    }
    private val sync by lazy { DriveMediaServers(share, repo) }
    private val file = DriveMediaServers.FILE

    private val plexPart = Json.parseToJsonElement("""{"plex":{"serverId":"srv1","serverName":"Home","changedAt":5}}""").jsonObject

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        store = MediaTesting.store()
        every { repo.store } returns store
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    private fun remote(data: JsonObject = plexPart, signIn: DriveMediaFile.SignIn? = null) =
        DriveMediaFile.encode(DriveMediaFile(data, signIn))

    private fun uploaded() = DriveMediaFile.decode(uploads.last().second)!!

    @Test fun aPushWithNothingSetUpMakesNoRequest() = runBlocking {
        sync.sync(drive, "tok", credentials = true, mayWrite = true)
        assertEquals(0, listCalls)
        assertTrue(uploads.isEmpty())
    }

    @Test fun aPullWithNothingHereStillReads() = runBlocking {
        files[file] = remote()
        sync.sync(drive, "tok", credentials = false, mayWrite = false)
        assertEquals(listOf(plexPart), received)
        assertTrue(uploads.isEmpty())
    }

    @Test fun theFirstPushWritesTheFile() = runBlocking {
        doc = plexPart
        sync.sync(drive, "tok", credentials = false, mayWrite = true)
        assertEquals(file, uploads.single().first)
        assertEquals(plexPart, uploaded().data)
        assertNull(uploaded().signIn)
    }

    @Test fun anUnreadableFileIsLeftAlone() = runBlocking {
        doc = plexPart
        files[file] = null
        sync.sync(drive, "tok", credentials = true, mayWrite = true)
        assertTrue(received.isEmpty())
        assertTrue(uploads.isEmpty())
    }

    @Test fun aBodyThatIsNotOursIsReplaced() = runBlocking {
        doc = plexPart
        files[file] = "{garbage"
        sync.sync(drive, "tok", credentials = false, mayWrite = true)
        assertTrue(received.isEmpty())
        assertEquals(plexPart, uploaded().data)
    }

    @Test fun anUnchangedBodyIsNotUploaded() = runBlocking {
        doc = plexPart
        files[file] = remote()
        sync.sync(drive, "tok", credentials = false, mayWrite = true)
        assertTrue(uploads.isEmpty())
    }

    @Test fun theSignInIsAdoptedWhenCredentialsSyncAndNotSignedIn() = runBlocking {
        files[file] = remote(signIn = DriveMediaFile.SignIn("tok-r", "Remote", true))
        sync.sync(drive, "tok", credentials = true, mayWrite = false)
        val setup = store.plex.first()!!
        assertEquals("tok-r", setup.accountToken)
        assertEquals("Remote", setup.accountName)
        assertTrue(setup.accountHasPass)
        assertEquals(1, appliedWaiting)
    }

    @Test fun theSignInIsNotAdoptedWithCredentialSyncOff() = runBlocking {
        files[file] = remote(signIn = DriveMediaFile.SignIn("tok-r", "Remote", true))
        sync.sync(drive, "tok", credentials = false, mayWrite = false)
        assertNull(store.plex.first())
        assertEquals(0, appliedWaiting)
    }

    @Test fun theSignInDoesNotReplaceOneHere() = runBlocking {
        store.signIn("mine", "Me", false)
        files[file] = remote(signIn = DriveMediaFile.SignIn("tok-r", "Remote", true))
        sync.sync(drive, "tok", credentials = true, mayWrite = false)
        assertEquals("mine", store.plex.first()!!.accountToken)
    }

    @Test fun theSignInIsNotAdoptedWhenPlexWasRemoved() = runBlocking {
        doc = plexPart
        val removed = SharedSetup.with(JsonObject(emptyMap()), SharedSetup.PLEX, SharedSetup.removed(9))
        files[file] = remote(data = removed, signIn = DriveMediaFile.SignIn("tok-r", "Remote", true))
        sync.sync(drive, "tok", credentials = true, mayWrite = true)
        assertNull(store.plex.first())
        assertNull("a removal carries no sign-in onward", uploaded().signIn)
    }

    @Test fun withCredentialsOnThisDevicesSignInIsWritten() = runBlocking {
        store.signIn("mine", "Me", true)
        doc = plexPart
        files[file] = remote(signIn = DriveMediaFile.SignIn("old", "Old", false))
        sync.sync(drive, "tok", credentials = true, mayWrite = true)
        assertEquals(DriveMediaFile.SignIn("mine", "Me", true), uploaded().signIn)
    }

    @Test fun withCredentialsOffTheRemoteSignInIsKept() = runBlocking {
        store.signIn("mine", "Me", true)
        doc = SharedSetup.with(plexPart, SharedSetup.SEERR, SharedSetup.seerr("https://x", 6))
        files[file] = remote(signIn = DriveMediaFile.SignIn("theirs", "Them", false))
        sync.sync(drive, "tok", credentials = false, mayWrite = true)
        assertEquals(DriveMediaFile.SignIn("theirs", "Them", false), uploaded().signIn)
        assertEquals("https://x", SharedSetup.seerrUrl(uploaded().data))
    }

    @Test fun aDriveFailureNeverFailsTheSync() = runBlocking {
        doc = plexPart
        coEvery { drive.listAll(any()) } throws java.io.IOException("offline")
        sync.sync(drive, "tok", credentials = true, mayWrite = true)
        coEvery { drive.listAll(any()) } returns emptyList()
        coEvery { drive.upload(any(), any(), any()) } returns Result.failure(java.io.IOException("quota"))
        sync.sync(drive, "tok", credentials = true, mayWrite = true)
        coVerify { drive.upload(any(), file, any()) }
    }

    @Test(expected = CancellationException::class)
    fun cancellingTheSyncIsNotSwallowed() = runBlocking {
        doc = plexPart
        coEvery { drive.listAll(any()) } throws CancellationException("stop")
        sync.sync(drive, "tok", credentials = true, mayWrite = true)
    }
}
