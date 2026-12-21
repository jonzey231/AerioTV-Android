package com.aeriotv.android.core.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LogSanitizerJellyfinTest {
    @Test fun `Jellyfin tokens, codes' secrets and passwords never reach a log`() {
        val lines = listOf(
            "Authorization: MediaBrowser Token=\"s3cretvalue\", Client=\"AerioTV\"",
            // A header map printed as it is, and the same inside JSON.
            "{Authorization=MediaBrowser Token=\"s3cretvalue\", Client=\"AerioTV\"}",
            """{"headers":"MediaBrowser Token=\"s3cretvalue\", Client=\"AerioTV\""}""",
            "GET http://h:8096/QuickConnect/Connect?secret=s3cretvalue",
            "GET http://h:8096/Videos/1/stream?static=true&ApiKey=s3cretvalue",
            """{"Authenticated":true,"Secret":"s3cretvalue","Code":"123456"}""",
            """{"User":{"Name":"alex"},"AccessToken":"s3cretvalue"}""",
            """{"Username":"alex","Pw":"s3cretvalue"}""",
        )
        for (line in lines) assertFalse(line, "s3cretvalue" in LogSanitizer.redact(line))
    }

    @Test fun `the rest of the authorization value stays readable`() {
        assertEquals(
            "{Authorization=MediaBrowser Token=\"***\", Client=\"AerioTV\"}",
            LogSanitizer.redact("{Authorization=MediaBrowser Token=\"abc\", Client=\"AerioTV\"}"),
        )
    }
}
