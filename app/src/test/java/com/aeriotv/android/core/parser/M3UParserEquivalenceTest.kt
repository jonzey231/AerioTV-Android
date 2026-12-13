package com.aeriotv.android.core.parser

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins [M3UParser.parseExtInf] to the regex implementation it replaced. The
 * reference below is the pre-optimisation code, verbatim.
 */
class M3UParserEquivalenceTest {

    private val legacyRegex = Regex("""([\w-]+)="([^"]*)"""")

    private fun legacy(line: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val commaIndex = line.lastIndexOf(',')
        if (commaIndex >= 0 && commaIndex < line.length - 1) {
            result["name"] = line.substring(commaIndex + 1).trim()
        }
        for (match in legacyRegex.findAll(line)) {
            result[match.groupValues[1].lowercase()] = match.groupValues[2]
        }
        return result
    }

    private fun check(line: String) = assertEquals("line: $line", legacy(line), M3UParser.parseExtInf(line))

    @Test
    fun realWorldLines() {
        listOf(
            """#EXTINF:-1 tvg-id="ch1.us" tvg-name="Channel 1" tvg-logo="http://x/1.png" group-title="News",Channel 1""",
            """#EXTINF:-1 tvg-id="" tvg-name="Movie (2024)" group-title="VOD | Action",Movie (2024)""",
            """#EXTINF:-1 TVG-ID="Up" Group-Title="Mixed Case",Name, with comma""",
            """#EXTINF:-1 radio="true" channel-id="7" uuid="abc-def",R""",
            """#EXTINF:-1 tvg-id=unquoted group-title="ok",Name""",
            """#EXTINF:-1 tvg-id="dup" tvg-id="second",Name""",
            """#EXTINF:-1 tvg-name="Café é ü 日本" group-title="FR | Cinéma",Café""",
            """#EXTINF:-1 name="override" ,tail""",
            """#EXTINF:-1 tvg-id="unterminated group-title="x",Name""",
            """#EXTINF:-1 =" "=" a="" ,""",
            "#EXTINF:-1",
            "",
            "xtvg-id=\"glued\"",
            "a=\"1\"b=\"2\"",
            "a=\"1\" =\"orphan\" b=\"2\"",
        ).forEach(::check)
    }

    @Test
    fun fuzzAgainstRegex() {
        val rnd = Random(7)
        val alphabet = "abcXYZ019_-=\" ,:#\\é日\t"
        repeat(200_000) {
            val len = rnd.nextInt(60)
            val sb = StringBuilder(len)
            repeat(len) { sb.append(alphabet[rnd.nextInt(alphabet.length)]) }
            check(sb.toString())
        }
    }
}
