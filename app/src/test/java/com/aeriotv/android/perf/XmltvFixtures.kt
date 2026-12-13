package com.aeriotv.android.perf

import java.io.File
import java.util.Random
import java.util.zip.GZIPOutputStream

/**
 * Synthetic XMLTV in the shape provider feeds use (epg.guru, Schedules Direct style): a
 * channel block, then programmes with a language-tagged title, description, categories,
 * xmltv_ns episode numbers, an icon, and the occasional marker tag and HTML entity.
 */
object XmltvFixtures {
    data class Shape(val channels: Int, val perChannel: Int, val seed: Long = 11L, val pretty: Boolean = false)

    fun channelKey(c: Int) = "ch$c.us"

    fun write(dest: File, shape: Shape, gzip: Boolean = false): File {
        val rnd = Random(shape.seed)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss Z").withZone(java.time.ZoneOffset.UTC)
        val base = java.time.Instant.parse("2026-12-13T00:00:00Z").toEpochMilli()
        val cats = listOf("Drama", "Comedy", "News", "Sports", "Movie", "Documentary", "Kids", "Reality")
        val out = if (gzip) GZIPOutputStream(dest.outputStream().buffered()) else dest.outputStream().buffered()
        out.writer(Charsets.UTF_8).buffered().use { w ->
            w.write("""<?xml version="1.0" encoding="UTF-8"?>""" + "\n<tv generator-info-name=\"fixture\">\n")
            for (c in 0 until shape.channels) {
                w.write("""<channel id="${channelKey(c)}"><display-name>Channel $c</display-name><icon src="http://logos.example/$c.png"/></channel>""" + "\n")
            }
            for (c in 0 until shape.channels) {
                var t = base + 1_800_000L * rnd.nextInt(4)
                for (k in 0 until shape.perChannel) {
                    val len = 1_800_000L * (1 + rnd.nextInt(3))
                    val sb = StringBuilder(480)
                    sb.append("""<programme start="${fmt.format(java.time.Instant.ofEpochMilli(t))}" stop="${fmt.format(java.time.Instant.ofEpochMilli(t + len))}" channel="${channelKey(c)}">""")
                    sb.append("""<title lang="en">Show ${rnd.nextInt(8000)} &amp; Friends</title>""")
                    if (k % 3 == 0) sb.append("""<sub-title lang="en">Episode ${k}</sub-title>""")
                    sb.append("""<desc lang="en">A synopsis of the programme that is long enough to look like real provider metadata, with a few clauses&#8217; worth of text so the parser has something to chew on.</desc>""")
                    sb.append("<category lang=\"en\">${cats[rnd.nextInt(cats.size)]}</category>")
                    if (k % 2 == 0) sb.append("<category lang=\"en\">${cats[rnd.nextInt(cats.size)]}</category>")
                    if (k % 4 == 0) sb.append("""<episode-num system="xmltv_ns">${rnd.nextInt(10)}.${rnd.nextInt(24)}.0/1</episode-num>""")
                    if (k % 5 == 0) sb.append("""<episode-num system="onscreen">S${1 + rnd.nextInt(9)}E${1 + rnd.nextInt(20)}</episode-num>""")
                    if (k % 3 == 1) sb.append("""<icon src="http://img.example/p/${rnd.nextInt(100000)}.jpg"/>""")
                    if (k % 7 == 0) sb.append("<new/>")
                    if (k % 9 == 0) sb.append("<previously-shown/>")
                    sb.append("</programme>\n")
                    if (shape.pretty) {
                        // Provider feeds are usually pretty-printed: whitespace text between every element.
                        val pretty = sb.toString().replace("><", ">\n      <").replaceFirst(">\n      <title", ">\n      <title")
                        sb.setLength(0); sb.append(pretty)
                    }
                    w.write(sb.toString())
                    t += len
                }
            }
            w.write("</tv>\n")
        }
        return dest
    }
}
