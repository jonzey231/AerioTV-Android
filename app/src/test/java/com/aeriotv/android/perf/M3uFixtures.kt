package com.aeriotv.android.perf

import java.io.File
import java.util.Random

/**
 * Deterministic synthetic playlists for the refresh benchmarks. Same seed, same
 * bytes, so a run today and a run in six months parse identical input.
 *
 * Shapes mirror what the app meets in the wild (see the comments in
 * PlaylistRepository.fetchChannelsFor): an Xtream get.php m3u_plus is a flat
 * dump of live + ALL VOD + ALL series, with attribute-heavy #EXTINF lines.
 */
object M3uFixtures {

    /** A full Xtream-panel dump: live channels first, then VOD and series rows. */
    data class Shape(val live: Int, val vod: Int, val series: Int, val seed: Long = 42L)

    /** ~53k live + ~195k VOD + ~45k series, the 538MB panel from the code comments, scaled by [scale]. */
    fun xcPanel(scale: Double = 1.0) = Shape(
        live = (53_000 * scale).toInt(),
        vod = (194_000 * scale).toInt(),
        series = (45_000 * scale).toInt(),
    )

    /** A plain 5k-channel M3U with no VOD (the common non-panel playlist). */
    fun plain(channels: Int = 5_000) = Shape(live = channels, vod = 0, series = 0)

    fun write(dest: File, shape: Shape, nonUtf8Tail: Boolean = false): File {
        val rnd = Random(shape.seed)
        dest.bufferedWriter(Charsets.UTF_8).use { w ->
            w.write("#EXTM3U\n")
            for (i in 0 until shape.live) {
                val group = GROUPS[rnd.nextInt(GROUPS.size)]
                w.write(
                    "#EXTINF:-1 tvg-id=\"ch$i.us\" tvg-name=\"Channel $i HD\" " +
                        "tvg-logo=\"http://logos.example.com/logo/$i.png\" " +
                        "tvg-chno=\"${i + 1}\" group-title=\"$group\",Channel $i HD\n" +
                        "http://panel.example.com:8080/live/user/pass/$i.ts\n",
                )
            }
            for (i in 0 until shape.vod) {
                // XC VOD rows carry an empty tvg-id and long titles + posters.
                w.write(
                    "#EXTINF:-1 tvg-id=\"\" tvg-name=\"Movie Title Number $i (2024)\" " +
                        "tvg-logo=\"http://image.example.com/t/p/w600_and_h900_bestv2/poster$i.jpg\" " +
                        "group-title=\"VOD | ${GROUPS[rnd.nextInt(GROUPS.size)]}\",Movie Title Number $i (2024)\n" +
                        "http://panel.example.com:8080/movie/user/pass/$i.mkv\n",
                )
            }
            for (i in 0 until shape.series) {
                w.write(
                    "#EXTINF:-1 tvg-id=\"\" tvg-name=\"Show $i S01 E${i % 24}\" " +
                        "tvg-logo=\"http://image.example.com/t/p/w600_and_h900_bestv2/show$i.jpg\" " +
                        "group-title=\"SERIES | ${GROUPS[rnd.nextInt(GROUPS.size)]}\",Show $i S01 E${i % 24}\n" +
                        "http://panel.example.com:8080/series/user/pass/$i.mkv\n",
                )
            }
        }
        if (nonUtf8Tail) {
            // A lone 0xE9 (Latin-1 "é") is malformed UTF-8: forces the ISO-8859-1 path.
            dest.appendBytes("#EXTINF:-1 tvg-id=\"tail\" group-title=\"Caf".toByteArray() + byteArrayOf(0xE9.toByte()) +
                "\",Tail\nhttp://panel.example.com:8080/live/user/pass/tail.ts\n".toByteArray())
        }
        return dest
    }

    private val GROUPS = listOf(
        "News", "Sports", "Movies", "Kids", "Music", "Documentary", "UK | Entertainment",
        "US | Local", "FR | Cinéma", "DE | Sport", "Premium", "PPV", "Radio", "24/7",
    )
}
