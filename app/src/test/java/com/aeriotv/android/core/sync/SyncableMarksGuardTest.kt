package com.aeriotv.android.core.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Source guard for the rule "server-only marks never leave this device".
 *
 * A watchlist or hidden mark on a title only a media server has must never go into a Dispatcharr Sync
 * or Google Drive row (an app without the media server feature would show a blank tile), and a
 * replace from another device must never take one off this device (that device could not have sent
 * it). The sync code enforces this at one checkpoint, [SyncableMarks]. This test reads the sync
 * sources and fails when the watchlist or hidden-titles store is read or rewritten for sync without
 * going through that checkpoint, or when the server-mark test is used directly instead of it.
 */
class SyncableMarksGuardTest {
    private val syncSources = File("src/main/java/com/aeriotv/android/core/sync")
    private val managers = listOf(
        "src/main/java/com/aeriotv/android/core/sync/DriveSyncManager.kt",
        "src/main/java/com/aeriotv/android/core/sync/dsync/DispatcharrSyncManager.kt",
    )
    private val stores = listOf("watchlistStore", "hiddenTitlesStore")
    private val storeCall = Regex("""\b(watchlistStore|hiddenTitlesStore)\b(\s*\.\s*(\w+))?""")

    private val rule = """
        |Server-only watchlist and hidden marks (titles only a media server has) must never leave this
        |device, and a replace from another device must never remove them. Every read of
        |watchlistStore / hiddenTitlesStore that builds sync data must go through SyncableMarks.outgoing(...),
        |and every keep-or-remove decision on a replace through SyncableMarks.shares / SyncableMarks.staysLocal
        |(app/src/main/java/com/aeriotv/android/core/sync/SyncableMarks.kt). Do not call
        |ServerKeys.isServerMark in the sync code: use the SyncableMarks checkpoint.
    """.trimMargin()

    /**
     * Uses of the stores that build no sync data, each matched on its exact code line, with the reason.
     * A new line that is not here and does not pass the checkpoint fails the test.
     */
    private val allowed = mapOf(
        "DsyncKey.Watchlist -> watchlistStore.observe(null).map { rows -> rows.map { it.key to it.playlistId } }" to
            "change detection only: a change marks the key dirty; the rows sent are built in build() through SyncableMarks",
        "DsyncKey.HiddenTitles -> hiddenTitlesStore.observe(null)" to
            "change detection only: a change marks the key dirty; the rows sent are built in build() through SyncableMarks",
    )

    /**
     * Store calls that write remote rows and can never remove a local one, so they need no check.
     * mergeRemote updates or adds only the rows the remote names (newest change wins) and leaves every
     * other local row, server-only marks included, as it is (DriveSyncKeepsServerMarksTest pulls through it).
     */
    private val mergeOnly = setOf("mergeRemote")

    private class Use(val file: String, val line: Int, val store: String, val call: String?, val code: String, val offset: Int)

    private fun code(file: File): String = stripComments(file.readText().replace("\r\n", "\n"))

    /** Blanks comments (keeping line breaks) so a line number in the code matches the file. */
    private fun stripComments(src: String): String {
        val out = StringBuilder(src.length)
        var i = 0
        var inString = false
        while (i < src.length) {
            val c = src[i]
            when {
                !inString && src.startsWith("//", i) -> {
                    while (i < src.length && src[i] != '\n') { out.append(' '); i++ }
                    continue
                }
                !inString && src.startsWith("/*", i) -> {
                    val end = src.indexOf("*/", i + 2).let { if (it < 0) src.length else it + 2 }
                    for (j in i until end) out.append(if (src[j] == '\n') '\n' else ' ')
                    i = end
                    continue
                }
                c == '"' && (i == 0 || src[i - 1] != '\\') -> inString = !inString
                c == '\n' -> inString = false
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun uses(): List<Use> = syncSources.walkTopDown()
        .filter { it.isFile && it.extension == "kt" && it.name != "SyncableMarks.kt" }
        .flatMap { f ->
            val text = code(f)
            storeCall.findAll(text).map { m ->
                val line = text.substring(0, m.range.first).count { it == '\n' } + 1
                Use(f.path.replace('\\', '/'), line, m.groupValues[1], m.groupValues[3].ifEmpty { null }, text, m.range.first)
            }
        }
        .toList()

    private val Use.at get() = "$file:$line"

    private fun lineText(code: String, offset: Int): String {
        val start = code.lastIndexOf('\n', offset - 1) + 1
        val end = code.indexOf('\n', offset).let { if (it < 0) code.length else it }
        return code.substring(start, end)
    }

    /** The statement around [offset]: its line plus the chained lines (".filter { ... }") under it. */
    private fun chain(code: String, offset: Int): String {
        val lines = code.substring(code.lastIndexOf('\n', offset - 1) + 1).split('\n')
        val out = StringBuilder(lines.first())
        for (l in lines.drop(1)) {
            if (!l.trimStart().startsWith(".")) break
            out.append('\n').append(l)
        }
        return out.toString()
    }

    /** The text of the { } block that opens at or after [from]. */
    private fun blockAfter(code: String, from: Int): String {
        val open = code.indexOf('{', from)
        if (open < 0) return ""
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return code.substring(open, i + 1)
            }
        }
        return code.substring(open)
    }

    /** The innermost { } block that contains [offset]. */
    private fun enclosingBlock(code: String, offset: Int): String {
        var depth = 0
        var i = offset
        while (i > 0) {
            i--
            when (code[i]) {
                '}' -> depth++
                '{' -> if (depth == 0) return blockAfter(code, i) else depth--
            }
        }
        return code
    }

    private fun problem(u: Use): String? {
        val line = lineText(u.code, u.offset).trim()
        if (u.call == null) {
            // The constructor parameter is the only place the bare store may appear.
            return if (Regex("""private val ${u.store}\s*:""").containsMatchIn(line)) null
            else "${u.at}: ${u.store} is used without a call (passed on or aliased), so the checkpoint cannot be checked: $line"
        }
        if (allowed.containsKey(line)) return null
        return when (u.call) {
            "allOnce" -> if (chain(u.code, u.offset).contains("SyncableMarks.")) null
                else "${u.at}: ${u.store}.allOnce() is read without SyncableMarks: $line"
            "rewrite" -> if (blockAfter(u.code, u.offset).contains("SyncableMarks.shares(")) null
                else "${u.at}: ${u.store}.rewrite { } replaces rows without SyncableMarks.shares deciding what it may touch: $line"
            "replaceScope" -> if (enclosingBlock(u.code, u.offset).contains("SyncableMarks.staysLocal(")) null
                else "${u.at}: ${u.store}.replaceScope(...) replaces a scope without keeping SyncableMarks.staysLocal rows: $line"
            in mergeOnly -> null
            else -> "${u.at}: ${u.store}.${u.call} is not a sync use this guard knows. Route it through SyncableMarks, " +
                "or add its exact line to the allow-list in SyncableMarksGuardTest with the reason it builds no sync data: $line"
        }
    }

    @Test
    fun theGuardFindsTheSyncReadsInBothManagers() {
        val found = uses()
        for (m in managers) {
            val inFile = found.filter { it.file.endsWith(m.removePrefix("src/main/java/")) }
            assertTrue("$m: no store reads found; has the file moved? Update SyncableMarksGuardTest.", inFile.any { it.call == "allOnce" })
        }
        // Today's known shape: 2 Drive builds, 4 Dispatcharr builds/probes, 2 Dispatcharr keep-on-replace reads.
        // A changed count is fine once the new use passes the checkpoint: update the number here.
        val changed = "the sync code's store uses changed; check each goes through SyncableMarks, then update this count"
        assertEquals("allOnce reads: $changed", 8, found.count { it.call == "allOnce" })
        assertEquals("rewrite blocks: $changed", 2, found.count { it.call == "rewrite" })
        assertEquals("replaceScope calls: $changed", 2, found.count { it.call == "replaceScope" })
    }

    @Test
    fun everySyncReadOfTheMarkStoresGoesThroughSyncableMarks() {
        val problems = uses().mapNotNull(::problem)
        if (problems.isNotEmpty()) fail("$rule\n\n" + problems.joinToString("\n"))
    }

    /**
     * Two checkpoints read no store, so the read check above cannot see them: the merged Drive file
     * (it drops server rows an earlier build wrote into Drive), and the one place a local mark becomes
     * a Dispatcharr row. Each must keep its SyncableMarks call.
     */
    private val storelessCheckpoints = listOf(
        Triple(managers[0], "DriveMerge.mergeWatchlist(", "SyncableMarks.outgoing("),
        Triple(managers[1], "private suspend fun markRow(", "SyncableMarks.staysLocal("),
    )

    @Test
    fun theCheckpointsThatReadNoStoreStillCallSyncableMarks() {
        val problems = mutableListOf<String>()
        for ((file, anchor, call) in storelessCheckpoints) {
            val text = code(File(file))
            var at = text.indexOf(anchor)
            if (at < 0) problems += "$file: '$anchor' is gone; point SyncableMarksGuardTest at where this now happens"
            while (at >= 0) {
                val line = text.substring(0, at).count { it == '\n' } + 1
                if (!blockAfter(text, at).contains(call)) problems += "$file:$line: '$anchor' no longer calls $call"
                at = text.indexOf(anchor, at + anchor.length)
            }
        }
        if (problems.isNotEmpty()) fail("$rule\n\n" + problems.joinToString("\n"))
    }

    @Test
    fun theSyncCodeNeverTestsForServerMarksDirectly() {
        val problems = syncSources.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "SyncableMarks.kt" }
            .flatMap { f ->
                code(f).split('\n').mapIndexedNotNull { i, l ->
                    if (l.contains("isServerMark") || l.contains("ServerKeys")) "${f.path.replace('\\', '/')}:${i + 1}: ${l.trim()}" else null
                }
            }
            .toList()
        if (problems.isNotEmpty()) fail("$rule\n\n" + problems.joinToString("\n"))
    }

    @Test
    fun theAllowListOnlyNamesLinesThatStillExist() {
        val lines = managers.flatMap { code(File(it)).split('\n').map(String::trim) }.toSet()
        for ((line, reason) in allowed) assertTrue("allow-listed line is gone, drop it ($reason): $line", line in lines)
    }

    @Test
    fun theStoresInTheGuardAreTheManagersOwn() {
        for (m in managers) {
            val text = File(m).readText()
            for (s in stores) assertTrue("$m should hold $s", Regex("""private val $s\s*:""").containsMatchIn(text))
        }
    }
}
