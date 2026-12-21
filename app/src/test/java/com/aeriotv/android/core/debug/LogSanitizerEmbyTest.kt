package com.aeriotv.android.core.debug

import org.junit.Assert.assertFalse
import org.junit.Test

class LogSanitizerEmbyTest {
    @Test fun `Emby tokens and passwords never reach a log`() {
        val lines = listOf(
            "X-Emby-Token: s3cretvalue",
            "X-Emby-Authorization: MediaBrowser Client=\"AerioTV\", Token=\"s3cretvalue\"",
            "GET http://h:8096/emby/Items?api_key=s3cretvalue&a=1",
            "GET http://h:8096/emby/Items?X-Emby-Token=s3cretvalue",
            """{"AccessToken":"s3cretvalue","ServerId":"x"}""",
            """{"Username":"alex","Pw":"s3cretvalue"}""",
            // Emby Connect: the account token header and a server's access key.
            "X-Connect-UserToken: s3cretvalue",
            """[{"SystemId":"x","AccessKey":"s3cretvalue"}]""",
            // The request server's Emby sign-in.
            """{"username":"alex","password":"s3cretvalue"}""",
            // An Emby Connect code being checked: with the device id it can be traded for a token.
            "GET https://connect.emby.media/service/pin?deviceId=d1&pin=s3cretvalue",
            // The shared Emby sign-in carries the request server's session.
            """{"embyAccount":{"userId":"u","seerrSession":"s3cretvalue"}}""",
        )
        for (line in lines) assertFalse(line, LogSanitizer.redact(line).contains("s3cretvalue"))
    }
}
