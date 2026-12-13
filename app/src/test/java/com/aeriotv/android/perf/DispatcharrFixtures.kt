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

    /** One page of /api/vod/movies/ shaped like the live server (nested logo object, ~16 fields). */
    fun vodMoviesPage(rows: Int, count: Int = 134_733, seed: Long = 7): String {
        val rnd = Random(seed)
        val sb = StringBuilder("""{"count":$count,"next":"http://192.168.100.190:9191/api/vod/movies/?page=2&page_size=$rows","previous":null,"results":[""")
        for (i in 0 until rows) {
            if (i > 0) sb.append(',')
            val id = 1000 + i
            val title = "${name(rnd, i)} (${1950 + rnd.nextInt(75)})"
            sb.append("""{"id":$id,"logo":{"id":${id + 5000},"name":"$title","url":"https://image.tmdb.org/t/p/w600_and_h900_bestv2/${"x".repeat(27)}$i.jpg","cache_url":"http://192.168.100.190:9191/api/vod/vodlogos/${id + 5000}/cache/?v=e00d804b","movie_count":1,"series_count":0,"is_used":true,"item_names":["Movie: $title"]},"custom_properties":null,"uuid":"ba2339f8-10a4-4905-b821-${"%012d".format(id)}","name":"$title","description":"${if (i % 3 == 0) "" else "A long enough synopsis of the film to look like real provider metadata text. ".repeat(3)}","year":${1950 + rnd.nextInt(75)},"rating":"${rnd.nextInt(10)}.0","genre":"Drama, Comedy","duration_secs":${if (i % 4 == 0) "null" else (3000 + rnd.nextInt(6000)).toString()},"tmdb_id":"${rnd.nextInt(900000)}","imdb_id":null,"language":"","is_adult":false,"created_at":"2026-10-31T21:32:41.326186Z","updated_at":"2026-10-31T21:32:41.328273Z"}""")
        }
        sb.append("]}")
        return sb.toString()
    }

    /** `/api/epg/grid/` body: [channels] guide keys x [perChannel] back-to-back programmes from one hour ago. */
    fun epgGridJson(channels: Int, perChannel: Int, seed: Long = 9, now: Long = System.currentTimeMillis()): String {
        val rnd = Random(seed)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(java.time.ZoneOffset.UTC)
        val sb = StringBuilder("""{"data":[""")
        var id = 100_000
        var first = true
        for (c in 0 until channels) {
            var t = now - 3_600_000L - rnd.nextInt(1_800_000)
            for (k in 0 until perChannel) {
                val len = (1_800_000L + 900_000L * rnd.nextInt(4))
                if (!first) sb.append(',')
                first = false
                sb.append("""{"id":${id++},"start_time":"${fmt.format(java.time.Instant.ofEpochMilli(t))}","end_time":"${fmt.format(java.time.Instant.ofEpochMilli(t + len))}","title":"Show ${rnd.nextInt(5000)} on ch$c","sub_title":${if (k % 3 == 0) "\"Episode ${k}\"" else "null"},"description":"${if (k % 2 == 0) "A short synopsis of the programme that is long enough to look like guide data from a provider feed." else ""}","tvg_id":"ch$c.us","season":${if (k % 4 == 0) "2" else "null"},"episode":${if (k % 4 == 0) "5" else "null"},"is_new":${k % 5 == 0},"is_live":false,"is_premiere":false,"is_finale":false}""")
                t += len
            }
        }
        sb.append("]}")
        return sb.toString()
    }

    /**
     * A grid server that honours `start` / `end` (Dispatcharr >= 0.30): one-hour programmes per
     * channel (offset by channel), present only between [horizonFrom] and [horizonTo], so a
     * day-chunk walk sees real days then empty ones. No window means the live -1h..+24h.
     * Bodies are cached per window so the server's generation cost is paid once.
     */
    fun epgGridWindowHandler(
        channels: Int,
        horizonFrom: Long,
        horizonTo: Long,
        now: Long = System.currentTimeMillis(),
    ): (Map<String, String>) -> String {
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(java.time.ZoneOffset.UTC)
        val hour = 3_600_000L
        val cache = java.util.concurrent.ConcurrentHashMap<Pair<Long, Long>, String>()
        return { q ->
            val from = q["start"]?.let { java.time.Instant.parse(it).toEpochMilli() } ?: (now - hour)
            val to = q["end"]?.let { java.time.Instant.parse(it).toEpochMilli() } ?: (now + 24 * hour)
            cache.getOrPut(from to to) {
                val sb = StringBuilder("""{"data":[""")
                var first = true
                var id = 1
                for (c in 0 until channels) {
                    val offset = (c % 4) * 900_000L
                    var t = Math.floorDiv(maxOf(from, horizonFrom) - offset, hour) * hour + offset
                    while (t < minOf(to, horizonTo)) {
                        if (t + hour > from && t >= horizonFrom) {
                            if (!first) sb.append(',')
                            first = false
                            sb.append("""{"id":${id++},"start_time":"${fmt.format(java.time.Instant.ofEpochMilli(t))}","end_time":"${fmt.format(java.time.Instant.ofEpochMilli(t + hour))}","title":"Show ${(t / hour + c) % 977} on ch$c","sub_title":null,"description":"A short synopsis of the programme that is long enough to look like guide data from a provider feed.","tvg_id":"ch$c.us","season":null,"episode":null,"is_new":false,"is_live":false,"is_premiere":false,"is_finale":false}""")
                        }
                        t += hour
                    }
                }
                sb.append("]}")
                sb.toString()
            }
        }
    }
}
