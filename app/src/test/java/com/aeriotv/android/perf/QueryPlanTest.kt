package com.aeriotv.android.perf

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.AerioDatabase
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Every @Query in every DAO, run through SQLite's EXPLAIN QUERY PLAN on the real schema, and
 * compared with `perf/query-plans/<Dao>.txt`. A plan that changes (an index no longer used, a new
 * full scan, a temporary sort) fails here, in every build, on any machine. See docs/Performance.md.
 *
 * Record with -PbenchRecord after an intended change. Recording refuses a new full scan of a large
 * table unless -PbenchAllowSlower is also given.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class QueryPlanTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AerioDatabase
    private val root = File(System.getProperty("bench.root") ?: "..")
    private val daoDir = File(root, "app/src/main/java/com/aeriotv/android/core/data/db/dao")
    private val planDir = File(root, "perf/query-plans")

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(context, AerioDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    private fun plan(sql: String): List<String> {
        val binds = arrayOfNulls<Any>(sql.count { it == '?' })
        return db.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN $sql", binds).use { c ->
            val detail = c.getColumnIndexOrThrow("detail")
            buildList { while (c.moveToNext()) add(c.getString(detail)) }
        }
    }

    @Test
    fun `every DAO query keeps the plan it was recorded with`() {
        val sources = daoDir.listFiles { f -> f.name.endsWith("Dao.kt") }.orEmpty().sortedBy { it.name }
        assertTrue("no DAO sources found under $daoDir", sources.isNotEmpty())
        val failures = ArrayList<String>()
        var total = 0
        for (source in sources) {
            val queries = DaoQueries.read(source)
            if (queries.isEmpty()) continue
            total += queries.size
            val now = queries.map { q -> q.name to plan(q.sql) }
            val text = render(now)
            val file = File(planDir, source.nameWithoutExtension + ".txt")
            val before = if (file.exists()) file.readText().replace("\r\n", "\n") else null
            if (Bench.recording) {
                val newScans = newLargeScans(before, now)
                if (newScans.isNotEmpty() && System.getProperty("bench.allowSlower") == null) {
                    failures += "${source.name}: new full scans of large tables, not recorded: ${newScans.joinToString()}. " +
                        "Add an index, or record with -PbenchAllowSlower and say why in the PR."
                    continue
                }
                file.parentFile.mkdirs()
                file.writeText(text)
            } else if (before != text) {
                failures += "${source.name}: query plans changed.\n" + diff(before.orEmpty(), text)
            }
        }
        assertTrue("found no queries; the DAO reader is broken", total > 50)
        if (failures.isNotEmpty()) {
            fail(
                "Query plans differ from perf/query-plans (see docs/Performance.md):\n" + failures.joinToString("\n\n") +
                    "\nIf the change is intended and no slower, re-record with -PbenchRecord.",
            )
        }
    }

    private fun render(plans: List<Pair<String, List<String>>>): String = buildString {
        append("# EXPLAIN QUERY PLAN for each query, written by QueryPlanTest (-PbenchRecord). Do not edit by hand.\n")
        for ((name, lines) in plans) {
            append("\n## ").append(name).append('\n')
            lines.forEach { append("  ").append(it).append('\n') }
        }
    }

    private fun parse(text: String?): Map<String, List<String>> {
        if (text == null) return emptyMap()
        val out = LinkedHashMap<String, MutableList<String>>()
        var current: MutableList<String>? = null
        text.lineSequence().forEach { line ->
            when {
                line.startsWith("## ") -> current = ArrayList<String>().also { out[line.removePrefix("## ")] = it }
                line.startsWith("  ") -> current?.add(line.trim())
            }
        }
        return out
    }

    /** Full scans of [LARGE] tables that the recorded plans did not already have. */
    private fun newLargeScans(before: String?, now: List<Pair<String, List<String>>>): List<String> {
        val old = parse(before)
        return now.flatMap { (name, lines) ->
            lines.filter { line -> isLargeScan(line) && line !in old[name].orEmpty() }.map { "$name ($it)" }
        }
    }

    private fun isLargeScan(line: String): Boolean {
        val m = Regex("""^SCAN (\w+)(.*)$""").find(line) ?: return false
        return m.groupValues[1] in LARGE && "USING" !in m.groupValues[2]
    }

    private fun diff(before: String, after: String): String {
        val a = parse(before)
        val b = parse(after)
        return (a.keys + b.keys).filter { a[it] != b[it] }.joinToString("\n") { k ->
            "  $k\n    was: ${a[k] ?: "(new query)"}\n    now: ${b[k] ?: "(removed)"}"
        }
    }

    private companion object {
        /** Tables that grow with the playlist or the guide, where a full scan is felt. */
        val LARGE = setOf("vod_title", "epg_programme", "channel_snapshot", "media_server_item", "media_server_link", "tmdb_art", "watch_progress")
    }
}

/**
 * Reads the SQL of each @Query from a DAO's source, so the plan test always checks the query that
 * ships, not a copy. Handles what the DAOs use: string literals joined with +, and `$CONST`
 * templates naming a `const val` in the same file or [KNOWN].
 */
object DaoQueries {
    data class Query(val name: String, val sql: String)

    fun read(file: File): List<Query> {
        val text = file.readText()
        val consts = Regex("""const val (\w+)\s*=\s*("(?:[^"\\]|\\.)*"|[\d_L]+)""").findAll(text)
            .associate { m -> m.groupValues[1] to unquote(m.groupValues[2]) }
        val out = ArrayList<Query>()
        var at = 0
        while (true) {
            val start = text.indexOf("@Query(", at)
            if (start < 0) break
            val end = closing(text, start + "@Query".length)
            val body = text.substring(start + "@Query(".length, end)
            val literals = Regex(""""((?:[^"\\]|\\.)*)"""").findAll(body).map { it.groupValues[1] }.joinToString("")
            var sql = unescape(literals)
            sql = Regex("""\$\{?(\w+)}?""").replace(sql) { m ->
                consts[m.groupValues[1]] ?: error("${file.name}: unknown constant ${m.value} in a query")
            }
            sql = Regex(""":\w+""").replace(sql, "?")
            val fn = Regex("""fun\s+(\w+)\s*\(""").find(text, end)?.groupValues?.get(1) ?: error("${file.name}: no function after @Query")
            out += Query("${file.nameWithoutExtension}.$fn", sql.replace(Regex("\\s+"), " ").trim())
            at = end
        }
        // Overloads share a name; number them so each keeps its own plan.
        return out.groupBy { it.name }.flatMap { (_, same) ->
            if (same.size == 1) same else same.mapIndexed { i, q -> q.copy(name = "${q.name}#${i + 1}") }
        }
    }

    private fun closing(text: String, open: Int): Int {
        var depth = 0
        var i = open
        var inString = false
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                if (c == '\\') i++ else if (c == '"') inString = false
            } else when (c) {
                '"' -> inString = true
                '(' -> depth++
                ')' -> if (--depth == 0) return i
            }
            i++
        }
        error("unbalanced @Query")
    }

    private fun unquote(v: String) = if (v.startsWith("\"")) unescape(v.substring(1, v.length - 1)) else v.replace("_", "").removeSuffix("L")

    private fun unescape(s: String) = s.replace("\\\"", "\"").replace("\\\\", "\\").replace("\\n", " ")
}
