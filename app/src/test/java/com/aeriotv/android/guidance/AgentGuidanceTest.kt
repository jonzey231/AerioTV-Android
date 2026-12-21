package com.aeriotv.android.guidance

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Keeps the guidance coding agents read (docs, `.claude/rules`, skills, agents) true to the code.
 * Runs in every build, so a rename, a move or a new package cannot leave the guidance behind.
 * See docs/Performance.md ("Keeping guidance current").
 *
 * What it checks:
 * - every file or folder path a guidance file names in backticks exists;
 * - every class it names in backticks (a word with two capitals, like `MediaServerSession`) is
 *   declared in the app, and a named member (`SharedSetup.KNOWN`) appears in that class's file;
 * - every skill or agent a guidance file names exists;
 * - every package under core/media is held by a coverage area in scripts/media-server-coverage.py;
 * - every timing suite has a baseline, and every baseline belongs to a suite.
 */
class AgentGuidanceTest {
    private val root = File(System.getProperty("bench.root") ?: "..").canonicalFile
    private val src = File(root, "app/src/main/java/com/aeriotv/android")
    private val test = File(root, "app/src/test/java/com/aeriotv/android")

    /** Guidance written for this repo's agents. Other files under .claude belong to their own tools. */
    private val guidance: List<File> = buildList {
        add(File(root, "docs/MediaServers.md"))
        add(File(root, "docs/Performance.md"))
        File(root, ".claude/rules").listFiles { f -> f.extension == "md" }?.let { addAll(it) }
        File(root, ".claude/agents").listFiles { f -> f.extension == "md" }?.let { addAll(it) }
        File(root, ".claude/skills").listFiles()?.mapNotNull { File(it, "SKILL.md").takeIf(File::exists) }?.let { addAll(it) }
    }.filter { it.exists() }

    /**
     * Names the guidance uses that are not declared here: classes of Android, Java and the libraries,
     * and words from a log or a command's output. Also a name for something about to exist, until it does.
     */
    private val outside = setOf(
        "ExoPlayer", "VideoFrameMetadataListener", "DataSource", "ConnectionPool", "OutOfMemoryError", "Log.d/v/i",
        "AerioFpsMatch", "TotalTime",
    )

    private val declarations: Map<String, File> by lazy {
        val out = HashMap<String, File>()
        // Classes, objects and top-level functions (composables are named like classes), plus file names.
        // An extension function (`fun Type.name`) does not declare Type: skip a name followed by a dot.
        val decl = Regex("""(?:class|object|interface|typealias|fun)\s+([A-Z]\w*+)(?!\.)""")
        val files = listOf(src, test, File(root, "app/src/androidTest"), File(root, "app/src/debug"), File(root, "app/src/github"),
            File(root, "app/src/benchmark"), File(root, "benchmark/src"))
            .filter { it.exists() }
            .flatMap { d -> d.walkTopDown().filter { it.extension == "kt" }.sortedBy { it.path }.toList() }
        // A file named after a class wins, so the answer does not depend on the order folders are walked.
        files.forEach { f -> out.putIfAbsent(f.nameWithoutExtension, f) }
        files.forEach { f -> decl.findAll(f.readText()).forEach { out.putIfAbsent(it.groupValues[1], f) } }
        out
    }

    private fun ticks(text: String): List<String> = Regex("`([^`\n]+)`").findAll(text).map { it.groupValues[1].trim() }.toList()

    private fun looksLikePath(t: String) =
        '/' in t && ' ' !in t && '<' !in t && '*' !in t && "..." !in t && "://" !in t && !t.startsWith("-") && !t.startsWith("@") &&
            !t.startsWith("/") && Regex("""^[\w./\-]+$""").matches(t)

    /** Every file and folder in the repo, as paths from the root, for suffix matching. */
    private val allPaths: List<String> by lazy {
        val skip = setOf(".git", "build", ".gradle", ".idea", "worktrees", ".kotlin")
        root.walkTopDown().onEnter { it.name !in skip }
            .map { "/" + it.relativeTo(root).path.replace('\\', '/') }.toList()
    }

    /** A path in guidance may be written from the root or shortened (`testing/FakeSession`). */
    private fun pathExists(t: String): Boolean {
        val clean = t.substringBefore(':').trimEnd('/')
        if (File(root, clean).exists()) return true
        return allPaths.any { it.endsWith("/$clean") || it.endsWith("/$clean.kt") }
    }

    @Test
    fun `guidance names only files, classes, skills and agents that exist`() {
        assertTrue("no guidance files found under $root", guidance.size >= 4)
        val problems = ArrayList<String>()
        val skills = File(root, ".claude/skills").list()?.toSet().orEmpty()
        val agents = File(root, ".claude/agents").list()?.map { it.removeSuffix(".md") }?.toSet().orEmpty()
        for (file in guidance) {
            val text = file.readText()
            val where = file.relativeTo(root).path.replace('\\', '/')
            for (t in ticks(text)) {
                if (t in outside) continue
                if (looksLikePath(t)) {
                    // What a build writes is not in the repo.
                    if (t.startsWith("build/") || "/build/" in t) continue
                    if (!pathExists(t)) problems += "$where: path `$t` does not exist"
                    continue
                }
                if ('<' in t) continue // a pattern such as `<Type>Client.kt`, not a name
                if (t.endsWith(".kt") && '/' !in t) {
                    if (declarations[t.removeSuffix(".kt")] == null) problems += "$where: file `$t` does not exist"
                    continue
                }
                val m = Regex("""^([A-Z][a-z0-9]+[A-Z]\w*)(?:\.(\w+))?(?:\(\))?$""").find(t) ?: continue
                val cls = m.groupValues[1]
                if (cls in outside) continue
                val declared = declarations[cls]
                if (declared == null) {
                    problems += "$where: `$t` names a class that is not declared anywhere"
                    continue
                }
                val member = m.groupValues[2]
                if (member.isNotEmpty() && member !in declared.readText()) {
                    problems += "$where: `$t`: ${declared.name} has no `$member`"
                }
            }
            Regex("""(?:the |use the |Use the )([a-z][a-z0-9-]+) (skill|agent)""").findAll(text).forEach { m ->
                val name = m.groupValues[1]
                val known = if (m.groupValues[2] == "skill") name in skills else name in agents
                if (!known && name !in setOf("device-logs", "perf-measure", "verify")) problems += "$where: names a ${m.groupValues[2]} `$name` that does not exist"
            }
        }
        if (problems.isNotEmpty()) {
            fail("Agent guidance is out of date. Fix the guidance in the same change:\n" + problems.joinToString("\n"))
        }
    }

    @Test
    fun `every media server package is held to a coverage floor`() {
        val script = File(root, "scripts/media-server-coverage.py").readText()
        val prefixes = Regex(""""(com/aeriotv/android/[\w/]+)"""").findAll(script).map { it.groupValues[1] }.toSet()
        val media = File(src, "core/media")
        val missing = media.walkTopDown().filter { it.isDirectory && it != media }
            .map { "com/aeriotv/android/" + it.relativeTo(src).path.replace('\\', '/') }
            .filter { pkg -> prefixes.none { pkg == it || pkg.startsWith("$it/") } }
            .toList()
        assertTrue("media server packages with no coverage area in scripts/media-server-coverage.py: $missing", missing.isEmpty())
    }

    @Test
    fun `every timing suite has a baseline and every baseline a suite`() {
        val suites = test.walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> Regex("""Bench\.Suite\("([\w.-]+)"\)""").findAll(f.readText()).map { it.groupValues[1] } }
            .toSet()
        val baselines = File(root, "perf/baselines/jvm").listFiles { f -> f.extension == "json" }?.map { it.nameWithoutExtension }?.toSet().orEmpty()
        assertTrue("timing suites with no baseline (record with -PbenchRecord): ${suites - baselines}", (suites - baselines).isEmpty())
        assertTrue("baselines with no suite (delete them on purpose): ${baselines - suites}", (baselines - suites).isEmpty())
    }
}
