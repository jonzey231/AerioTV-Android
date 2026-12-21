package com.aeriotv.android.core.media

/**
 * Made-up Plex and Seerr answers kept as files under app/src/test/resources/media-server/. Their
 * shapes follow the fake servers the Apple simulator runs use (.github/apple-sim/fake_media.py).
 */
object MediaFixtures {
    fun read(path: String): String {
        val stream = MediaFixtures::class.java.classLoader!!.getResourceAsStream("media-server/$path")
            ?: error("No fixture media-server/$path")
        return stream.bufferedReader().use { it.readText() }
    }

    fun plex(name: String) = read("plex/$name")

    fun seerr(name: String) = read("seerr/$name")

    fun emby(name: String) = read("emby/$name")

    fun jellyfin(name: String) = read("jellyfin/$name")
}
