package com.aeriotv.android.perf

import java.util.Random

/**
 * Synthetic Dispatcharr responses with the SHAPE of the real ones: a channel row
 * carries 35 fields (the app reads ~10; `streams` is an id array), an EPGData row
 * carries a handful of unused fields. The channel field list was copied from a
 * live Dispatcharr 0.34.1 server; the sizes below are that server's (7,894
 * channels, ~16,700 EPGData rows). The extra fields are what a JsonElement
 * tree pays for and a direct decode skips, so leaving them out would flatter the
 * old code. Deterministic (fixed seed).
 */
object DispatcharrFixtures {

    fun channelsJson(n: Int, seed: Long = 1): String {
        val rnd = Random(seed)
        val sb = StringBuilder(n * 900)
        sb.append('[')
        for (i in 0 until n) {
            if (i > 0) sb.append(',')
            val num = if (rnd.nextInt(20) == 0) "null" else "${14000 + i}.0"
            val n1 = name(rnd, i)
            val group = rnd.nextInt(40)
            val logo = rnd.nextInt(200_000)
            // Field list copied from a live Dispatcharr 0.34.1 /api/channels/channels/ row.
            sb.append(
                """{"id":${64000 + i},"channel_number":$num,"name":"$n1","channel_group_id":$group,"tvg_id":null,""" +
                    """"tvc_guide_stationid":null,"epg_data_id":null,"streams":[${540000 + i}],"stream_profile_id":null,""" +
                    """"uuid":"${java.util.UUID(rnd.nextLong(), rnd.nextLong())}","logo_id":$logo,"user_level":0,"is_adult":false,""" +
                    """"is_catchup":${rnd.nextInt(10) == 0},"catchup_days":${rnd.nextInt(8)},"is_radio":false,"hidden_from_output":false,""" +
                    """"auto_created":false,"auto_created_by":null,"auto_created_by_name":null,"override":null,"source_stream":null,""" +
                    """"effective_name":"$n1","effective_channel_number":$num,"effective_channel_group_id":$group,"effective_logo_id":$logo,""" +
                    """"effective_tvg_id":null,"effective_tvc_guide_stationid":null,"effective_epg_data_id":null,""" +
                    """"effective_stream_profile_id":null,"effective_is_radio":false}""",
            )
        }
        sb.append(']')
        return sb.toString()
    }

    /** A DRF envelope around the same rows. */
    fun channelsEnvelope(n: Int, seed: Long = 1): String =
        """{"count":$n,"next":null,"previous":null,"results":${channelsJson(n, seed)}}"""

    fun epgDataJson(n: Int, seed: Long = 2): String {
        val rnd = Random(seed)
        val sb = StringBuilder(n * 200)
        sb.append('[')
        for (i in 0 until n) {
            if (i > 0) sb.append(',')
            sb.append(
                """{"id":$i,"tvg_id":"epg$i.us","name":"EPG Channel $i","icon_url":"http://logos.example.com/$i.png",""" +
                    """"epg_source":${rnd.nextInt(8)},"created_at":"2026-01-01T00:00:00Z"}""",
            )
        }
        sb.append(']')
        return sb.toString()
    }

    /** Mixed-case names with ties, so a sort has real comparisons to do. */
    fun name(rnd: Random, i: Int): String {
        val words = listOf("ESPN", "espn", "Fox", "FOX", "CNN", "bbc", "BBC", "Sky", "ABC", "NBC", "HBO", "Cinéma", "Sport")
        return "${words[rnd.nextInt(words.size)]} ${rnd.nextInt(300)} ${if (i % 7 == 0) "HD" else "sd"}"
    }
}
