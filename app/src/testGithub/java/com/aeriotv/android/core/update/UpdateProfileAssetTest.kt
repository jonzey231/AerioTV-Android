package com.aeriotv.android.core.update

import org.junit.Assert.assertEquals
import org.junit.Test

/** A release may carry an install profile beside its one APK; an update never depends on it. */
class UpdateProfileAssetTest {
    private fun asset(name: String, size: Long = 32_000, state: String = "uploaded", scheme: String = "https") =
        UpdateChecker.GithubAsset(name, size, state, "$scheme://example.test/$name")

    private val apk = asset("AerioTV-1.apk", 14_000_000)

    private fun offer(vararg assets: UpdateChecker.GithubAsset) =
        UpdateChecker().offer(UpdateChecker.GithubRelease("v1", assets = assets.toList()), "1")

    private fun profileOf(vararg assets: UpdateChecker.GithubAsset) =
        (offer(*assets) as UpdateChecker.Outcome.UpdateAvailable).info.profileUrl

    @Test
    fun theProfileIsOfferedWithTheApk() =
        assertEquals("https://example.test/AerioTV-1.dm", profileOf(apk, asset("AerioTV-1.dm")))

    @Test
    fun anUnusableProfileIsLeftOut() {
        assertEquals("", profileOf(apk))
        assertEquals("", profileOf(apk, asset("a.dm", size = 0)))
        assertEquals("", profileOf(apk, asset("a.dm", size = 50_000_000)))
        assertEquals("", profileOf(apk, asset("a.dm", state = "starter")))
        assertEquals("", profileOf(apk, asset("a.dm", scheme = "http")))
        assertEquals("", profileOf(apk, asset("a.dm"), asset("b.dm")))
    }

    @Test
    fun aProfileAloneIsNotAnUpdate() =
        assertEquals(UpdateChecker.Outcome.NotReady, offer(asset("AerioTV-1.dm")))
}
