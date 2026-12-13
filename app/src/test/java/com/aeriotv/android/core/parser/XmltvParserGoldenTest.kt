package com.aeriotv.android.core.parser

import com.aeriotv.android.core.data.EPGProgramme
import com.aeriotv.android.perf.XmltvFixtures
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Pins XMLTVParser's output byte-for-byte: digests recorded from the parser before its
 * per-tag allocations were trimmed. Any behavioural change in what it returns fails here.
 */
@RunWith(RobolectricTestRunner::class)
class XmltvParserGoldenTest {

    private fun digest(list: List<EPGProgramme>): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (p in list) md.update((p.toString() + "\n").toByteArray())
        return md.digest().joinToString("") { "%02x".format(it) } + "/" + list.size
    }

    private val edge = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE tv SYSTEM "xmltv.dtd">
<tv>
  <channel id="a"><display-name>A</display-name></channel>
  <programme start="20261213180000 +0000" stop="20261213190000 +0000" channel="a">
    <title lang="en">  Spaced &amp; Title  </title>
    <title lang="fr">Second title ignored</title>
    <sub-title>Sub &nbsp;title</sub-title>
    <desc>First desc</desc><desc>Second desc ignored</desc>
    <category>Drama</category><category>  </category><category>Comedy</category>
    <episode-num system="xmltv_ns">2.4.0/2</episode-num>
    <episode-num system="onscreen">S9E9</episode-num>
    <icon src=" http://x/i.png "/><icon src="http://x/second.png"/>
    <new/><previously-shown/><premiere/><live/>
  </programme>
  <programme start="20261213190000" stop="20261213200000" channel="A ">
    <title><![CDATA[CDATA <title>]]></title><desc>é€ 😀 text</desc>
    <episode-num system="onscreen">3x05</episode-num>
  </programme>
  <programme start="bad" stop="20261213210000" channel="a"><title>Bad start</title></programme>
  <programme start="20261213210000 +0100" stop="20261213220000 +0100" channel="b"><desc>no title</desc></programme>
  <programme start="20261213220000 -0500" stop="20261213230000 -0500" channel="b"><title>Tz</title><category>X</category></programme>
  <programme start="20261213230000" stop="20261214000000" channel=""><title>No channel</title></programme>
  <programme start="20261214010000" stop="20261214020000" channel="a">
    <title>Mixed <b>bold</b> tail</title><desc>head<i>i</i>after</desc><category>C<x/>D</category>
  </programme>
  <programme start="20261214000000" stop="20261214010000" channel="a">
    <title>Nested</title><credits><actor>Someone</actor></credits><episode-num system="dd_progid">EP0123</episode-num>
  </programme>
</tv>"""

    private fun fixture(name: String, shape: XmltvFixtures.Shape): File =
        XmltvFixtures.write(File(System.getProperty("java.io.tmpdir"), "golden-$name.xml"), shape)

    @Test
    fun edgeCases() {
        val all = XMLTVParser.parse(edge.byteInputStream())
        println("GOLDEN edge ${digest(all)}")
        val filtered = XMLTVParser.parse(edge.byteInputStream(), setOf("a", "b"))
        println("GOLDEN edgeFiltered ${digest(filtered)}")
        assertEquals(EXPECT_EDGE, digest(all))
        assertEquals(EXPECT_EDGE_FILTERED, digest(filtered))
    }

    @Test
    fun compactAndPrettyFeeds() {
        val compact = XMLTVParser.parseFile(fixture("compact", XmltvFixtures.Shape(40, 30)))
        val pretty = XMLTVParser.parseFile(fixture("pretty", XmltvFixtures.Shape(40, 30, pretty = true)))
        println("GOLDEN compact ${digest(compact)}")
        println("GOLDEN pretty ${digest(pretty)}")
        assertEquals(EXPECT_COMPACT, digest(compact))
        assertEquals(EXPECT_PRETTY, digest(pretty))
    }

    private companion object {
        const val EXPECT_EDGE = "1fa234dd1c439ddac03d2a1e58ccc82926f2e769605adfc9377b6b06bb1b92d2/6"
        const val EXPECT_EDGE_FILTERED = "c5253956babb3cc9a6b8e7a8195b665ffd53f40c30c9906df017833aac696767/5"
        const val EXPECT_COMPACT = "ca63c4f9a89a32fc1bea9fa0382e9d092cc935e3ca1ed8552edce8d9894288cf/1200"
        const val EXPECT_PRETTY = "ca63c4f9a89a32fc1bea9fa0382e9d092cc935e3ca1ed8552edce8d9894288cf/1200"
    }
}
