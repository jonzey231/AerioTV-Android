package com.aeriotv.android.core.media.live

import com.aeriotv.android.core.media.seerr.KtorSeerrTransport
import com.aeriotv.android.core.media.seerr.SeerrClient
import com.aeriotv.android.core.media.seerr.SeerrList
import com.aeriotv.android.core.media.seerr.SeerrSignIn
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The app's request server client signing in with an Emby account on a real Jellyseerr (or Seerr)
 * set up for that Emby server: open question 13 of `media-server/emby/README.md`. Skipped unless
 * `-PseerrLive=<address>` is given; the CI job sets the request server up for the Emby server
 * [EmbyLiveContractTest] uses, with the same account.
 */
class SeerrEmbyLiveContractTest {
    private val address = System.getProperty("seerr.live.url").orEmpty()
    private val user = System.getProperty("emby.live.user") ?: "contract"
    private val password = System.getProperty("emby.live.password") ?: "contract-pass"
    private val out = File(System.getProperty("seerr.live.out") ?: "build/reports/seerr-live")
    private val report = LiveReport("Request server with Emby")

    @Test
    fun theAppSignsInToTheRequestServerWithEmby() = runBlocking {
        assumeTrue("set -PseerrLive=<address> to run against a real request server", address.isNotBlank())
        val client = SeerrClient(KtorSeerrTransport(), address.trimEnd('/'))
        try {
            val type = client.mediaServerType()
            report.must("settings say the request server is set up for Emby (3)", type == 3, "mediaServerType=$type")
            report.answer(13, "mediaServerType for Emby in /api/v1/settings/public", "$type")
            val wrong = client.signInEmby(user, "not-the-password")
            report.must("a wrong Emby password is refused", wrong == SeerrSignIn.Refused, "$wrong")
            val ok = client.signInEmby(user, password)
            report.must("the Emby account signs in and gets a session", ok is SeerrSignIn.Ok)
            report.answer(13, "POST /api/v1/auth/jellyfin with {username, password} gives a connect.sid cookie", if (ok is SeerrSignIn.Ok) "yes: ${ok.session.substringBefore('=')}" else "no: $ok")
            if (ok is SeerrSignIn.Ok) {
                val page = client.list(SeerrList.TRENDING, ok.session)
                report.must("the session reads a discover list", page != null, "${page?.items?.size} titles")
            }
        } finally {
            out.mkdirs()
            report.write(File(out, "report.md"), File(out, "findings.json"))
        }
        report.assertNoFailures()
    }
}
