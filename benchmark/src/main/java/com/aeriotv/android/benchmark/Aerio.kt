package com.aeriotv.android.benchmark

import android.app.UiModeManager
import android.content.Intent
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import java.util.regex.Pattern

/**
 * Shared plumbing for the device benchmarks: the fake servers, setting the app up once, and moving
 * around it the way a person does, with the D-pad on Android TV and taps on a phone.
 *
 * What a benchmark waits for is content on screen (a movie title, a channel), never a fixed sleep,
 * so a slower app makes a slower number rather than a failed or flaky run.
 */
object Aerio {
    const val PKG = "com.aeriotv.android"
    const val PLEX_TV = 18191
    const val PMS = 18192
    const val EMBY = 18193
    const val XTREAM = 18194
    private const val HOST = "http://127.0.0.1"
    private const val TAG = "AerioBench"
    private const val TAB_WAIT_MS = 60_000L

    val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val device: UiDevice by lazy { UiDevice.getInstance(instrumentation) }

    val isTv: Boolean by lazy {
        instrumentation.context.getSystemService(UiModeManager::class.java).currentModeType ==
            Configuration.UI_MODE_TYPE_TELEVISION
    }

    /** Iterations per benchmark: instrumentation argument aerio.iterations, default 5. */
    val iterations: Int get() = InstrumentationRegistry.getArguments().getString("aerio.iterations")?.toIntOrNull() ?: 5

    /**
     * Which media servers the app is set up with: instrumentation argument aerio.servers, "both"
     * (the default, and what the baselines hold), "plex" or "emby". Clear the app's data between
     * runs with different servers: a set-up app keeps the ones it has.
     */
    private val servers get() = InstrumentationRegistry.getArguments().getString("aerio.servers") ?: "both"
    private val withPlex get() = servers != "emby"
    private val withEmby get() = servers != "plex"

    // ------------------------------------------------------------------ fake servers

    @Volatile private var setupResult: String? = null

    private val fakes: List<FakeHttp> by lazy {
        val xtreamBase = "$HOST:$XTREAM"
        // The video is made before the first benchmark, never while one is timed.
        Media.video
        Catalog.xmltv(xtreamBase)
        listOf(
            FakeHttp("plex.tv", PLEX_TV) { Catalog.plexTv(it, "$HOST:$PMS") },
            FakeHttp("pms", PMS, Catalog::pms),
            FakeHttp("emby", EMBY, CatalogEmby::emby),
            FakeHttp("xtream", XTREAM) { r ->
                if (r.path == "/_setup") {
                    setupResult = if (r.query["ok"] == "1") "ok" else (r.query["error"] ?: "failed")
                    Response.json("{}")
                } else {
                    Catalog.xtream(r, xtreamBase)
                }
            },
        ).map { it.start() }
    }

    private fun hits(server: String, path: String) = fakes.first { it.name == server }.hits[path]?.get() ?: 0

    // ------------------------------------------------------------------ setup

    @Volatile private var ready = false

    /**
     * Sets the app up against the fakes (once per run) and lets it load everything: the playlist,
     * the guide, both On Demand catalogs and the media server libraries. Benchmarks measure a set-up app, as
     * people use it, not its first sync.
     */
    fun prepare(scope: MacrobenchmarkScope) {
        fakes
        if (ready) return
        setupResult = null
        device.executeShellCommand(
            "am start -W -n $PKG/.bench.BenchSetupActivity --es xtream $HOST:$XTREAM " +
                (if (withPlex) "--es pms $HOST:$PMS " else "") + (if (withEmby) "--es emby $HOST:$EMBY " else "") +
                "--es report $HOST:$XTREAM",
        )
        val end = SystemClock.uptimeMillis() + 5 * 60_000
        while (setupResult == null && SystemClock.uptimeMillis() < end) Thread.sleep(500)
        check(setupResult == "ok") { "Benchmark setup in the app failed: ${setupResult ?: "no answer in 5 minutes"}" }

        scope.startActivityAndWait()
        awaitLiveTv()
        openTab("Movies")
        awaitMovies()
        openTab("TV Shows")
        awaitShows()
        // The library syncs start a few seconds after launch and read every page.
        val movies = pages(Catalog.MOVIE_TITLES - Catalog.PLEX_MOVIES_FROM)
        val shows = pages(Catalog.SHOW_TITLES - Catalog.PLEX_SHOWS_FROM)
        val emby = pages(CatalogEmby.MOVIES_TO - CatalogEmby.MOVIES_FROM) + pages(CatalogEmby.SHOWS_TO - CatalogEmby.SHOWS_FROM)
        fun plexRead() = hits("pms", "/library/sections/1/all") >= movies && hits("pms", "/library/sections/2/all") >= shows
        val syncEnd = SystemClock.uptimeMillis() + 5 * 60_000
        while ((withPlex && !plexRead()) || (withEmby && CatalogEmby.libraryPages.get() < emby)) {
            check(SystemClock.uptimeMillis() < syncEnd) { "The app did not read the media server libraries in 5 minutes" }
            Thread.sleep(1_000)
        }
        Log.i(TAG, "setup done; requests: " + fakes.joinToString { s -> "${s.name}=${s.hits.values.sumOf { it.get() }}" })
        // Let the writes behind the sync finish before anything is timed.
        Thread.sleep(15_000)
        scope.killProcess()
        ready = true
    }

    private fun pages(titles: Int) = (titles + 199) / 200

    // ------------------------------------------------------------------ what content looks like

    private fun waitFor(what: String, timeoutMs: Long = 30_000, found: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (found()) return
            dismissSystemStall()
            Thread.sleep(100)
        }
        fail("$what did not show within ${timeoutMs / 1000} s")
    }

    /**
     * A freshly wiped emulator can put "Process system isn't responding" over the app. That is the
     * emulator catching up, so wait it out. The same dialog about the app itself is left alone:
     * the benchmark must fail on it.
     */
    private fun dismissSystemStall() {
        val title = runCatching { device.findObject(By.pkg("android").textContains("isn't responding"))?.text }.getOrNull() ?: return
        if ("Aerio" in title) return
        Log.w(TAG, "dismissing: $title")
        runCatching { device.findObject(By.pkg("android").text("Wait"))?.click() }
    }

    /** Compose does not always report changes to accessibility; drop the cached tree (API 34+). */
    private fun fresh() {
        if (android.os.Build.VERSION.SDK_INT >= 34) runCatching { instrumentation.uiAutomation.clearCache() }
    }

    /** Node by node: one that changes while it is read is skipped, not the whole screen. */
    private fun anyText(test: (String) -> Boolean): Boolean {
        fresh()
        val nodes = runCatching { device.findObjects(By.pkg(PKG)) }.getOrDefault(emptyList())
        return nodes.any { o ->
            runCatching {
                val t = o.text
                val d = o.contentDescription
                (t != null && test(t)) || (d != null && test(d))
            }.getOrDefault(false)
        }
    }

    /** A screenshot and UI dump for a failure, under the benchmark app's files (pulled by CI). */
    fun capture(label: String) {
        runCatching {
            val dir = java.io.File(instrumentation.context.getExternalFilesDir(null), "failures").apply { mkdirs() }
            val name = "${System.currentTimeMillis()}-${label.replace(Regex("[^A-Za-z0-9]+"), "_").take(40)}"
            device.takeScreenshot(java.io.File(dir, "$name.png"))
            device.dumpWindowHierarchy(java.io.File(dir, "$name.xml"))
        }.onFailure { Log.w(TAG, "capture failed", it) }
    }

    private fun fail(message: String): Nothing {
        capture(message)
        throw AssertionError("$message (on screen: ${onScreenText().take(12)})")
    }

    fun onScreenText(): List<String> = runCatching {
        device.findObjects(By.pkg(PKG)).flatMap { o -> runCatching { listOfNotNull(o.text, o.contentDescription) }.getOrDefault(emptyList()) }
            .filter { it.isNotBlank() }.distinct()
    }.getOrDefault(emptyList())

    // Cards can be merged nodes ("The Amber Harbour, 1985, On Plex"): any part may be the title.
    private fun parts(s: String) = s.split(", ").map { it.trim() }
    private fun isMovie(s: String) = parts(s).any { Catalog.titleStart.matches(it) && !Catalog.showEnd.matches(it) }
    private fun isShow(s: String) = parts(s).any { Catalog.titleStart.matches(it) && Catalog.showEnd.matches(it) }

    /** A guide row is one node, "1, Bench TV 1, now: Programme 33", so the name is looked for inside it. */
    fun awaitLiveTv(timeoutMs: Long = 60_000) = waitFor("A Live TV channel", timeoutMs) { anyText { "Bench TV " in it } }
    fun awaitMovies(timeoutMs: Long = 60_000) = waitFor("A movie", timeoutMs) { anyText(::isMovie) }
    fun awaitShows(timeoutMs: Long = 60_000) = waitFor("A show", timeoutMs) { anyText(::isShow) }
    fun awaitPlay(timeoutMs: Long = 30_000) = waitFor("A Play button", timeoutMs) { anyText { it.startsWith("Play") } }

    // ------------------------------------------------------------------ moving around

    fun key(code: Int, times: Int = 1, gapMs: Long = 150) {
        repeat(times) {
            device.pressKeyCode(code)
            Thread.sleep(gapMs)
        }
    }

    private fun focusedBounds() = fresh().let { runCatching { device.findObject(By.focused(true))?.visibleBounds }.getOrNull() }

    /** The text and descriptions of the focused node and everything inside it. */
    private fun focusedTexts(): List<String> {
        fresh()
        val focused = runCatching { device.findObject(By.focused(true)) }.getOrNull() ?: return emptyList()
        val out = ArrayList<String>()
        fun walk(o: androidx.test.uiautomator.UiObject2, depth: Int) {
            runCatching {
                o.text?.let(out::add)
                o.contentDescription?.let(out::add)
                if (depth < 4) o.children.forEach { walk(it, depth + 1) }
            }
        }
        walk(focused, 0)
        return out
    }

    /** Opens a main tab: the bottom bar on a phone, the top bar's pills (focus follows) on a TV. */
    fun openTab(tab: String) {
        if (!isTv) {
            // The VOD tabs join the bar once the catalog has loaded; wait, as on a TV below. A word
            // elsewhere on the screen is not the tab: the bar is at the bottom.
            fun item() = device.findObjects(By.text(tab).pkg(PKG))
                .mapNotNull { o -> runCatching { o to o.visibleBounds }.getOrNull() }
                .filter { it.second.top > device.displayHeight * 4 / 5 }
                .maxByOrNull { it.second.top }
            val deadline = System.currentTimeMillis() + TAB_WAIT_MS
            var target = item()
            while (target == null && System.currentTimeMillis() < deadline) {
                Thread.sleep(500)
                fresh()
                target = item()
            }
            (target ?: fail("No \"$tab\" tab after ${TAB_WAIT_MS / 1000} s")).first.click()
            return
        }
        key(KeyEvent.KEYCODE_DPAD_UP, 6, 80)
        // The VOD tabs join the bar once the catalog has loaded, which on a fresh install comes
        // after Live TV shows: wait for the pill rather than failing on the first look.
        fun pill() = device.findObjects(By.text(tab).pkg(PKG))
            .mapNotNull { o -> runCatching { o.visibleBounds }.getOrNull() }
            .firstOrNull { it.bottom < device.displayHeight / 6 }
        val deadline = System.currentTimeMillis() + TAB_WAIT_MS
        while (pill() == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(500)
            fresh()
            key(KeyEvent.KEYCODE_DPAD_UP)
        }
        repeat(16) {
            val pill = pill() ?: fail("No \"$tab\" tab in the top bar after ${TAB_WAIT_MS / 1000} s")
            val f = focusedBounds()
            when {
                f != null && f.contains(pill.centerX(), pill.centerY()) && f.width() < device.displayWidth / 5 -> return
                f == null || f.top > device.displayHeight / 6 -> key(KeyEvent.KEYCODE_DPAD_UP)
                f.centerX() < pill.centerX() -> key(KeyEvent.KEYCODE_DPAD_RIGHT)
                else -> key(KeyEvent.KEYCODE_DPAD_LEFT)
            }
        }
        fail("Focus did not reach the \"$tab\" tab")
    }

    /** A sub-tab (For You, Library, Browse) by its text. */
    fun openSubTab(name: String) {
        val o = device.findObject(By.text(name).pkg(PKG)) ?: fail("No \"$name\"")
        if (!isTv) {
            o.click()
            return
        }
        repeat(12) {
            val target = runCatching { device.findObject(By.text(name).pkg(PKG))?.visibleBounds }.getOrNull() ?: return
            val f = focusedBounds()
            when {
                f != null && f.contains(target.centerX(), target.centerY()) -> { key(KeyEvent.KEYCODE_DPAD_CENTER); return }
                f == null || f.centerY() < target.top -> key(KeyEvent.KEYCODE_DPAD_DOWN)
                f.centerY() > target.bottom -> key(KeyEvent.KEYCODE_DPAD_UP)
                f.centerX() < target.centerX() -> key(KeyEvent.KEYCODE_DPAD_RIGHT)
                else -> key(KeyEvent.KEYCODE_DPAD_LEFT)
            }
        }
    }

    /** Opens the first title of the visible grid: its page, not the grid, must show afterwards. */
    fun openFirstTitle() {
        if (isTv) {
            // Down from the sub-tabs until focus rests on a poster, then select it.
            repeat(8) {
                if (focusedTexts().any(::isMovie)) {
                    key(KeyEvent.KEYCODE_DPAD_CENTER)
                    return
                }
                key(KeyEvent.KEYCODE_DPAD_DOWN, gapMs = 400)
            }
            fail("Focus did not reach a poster")
        }
        val first = device.findObjects(By.pkg(PKG))
            .filter { o -> runCatching { (o.text ?: o.contentDescription)?.let(::isMovie) == true }.getOrDefault(false) }
            .mapNotNull { o -> runCatching { o to o.visibleBounds }.getOrNull() }
            .minWithOrNull(compareBy({ it.second.top }, { it.second.left }))
            ?: fail("No title to open")
        first.first.click()
    }

    /** Presses the title page's Play button (the playlist's when there are several). */
    fun pressPlay() {
        val buttons = device.findObjects(By.text(Pattern.compile("^Play.*")).pkg(PKG))
        val play = buttons.firstOrNull { it.text == "Play" || it.text == "Play from Playlist" } ?: buttons.firstOrNull()
            ?: fail("No Play button")
        if (!isTv) {
            play.click()
            return
        }
        repeat(12) {
            val target = runCatching { play.visibleBounds }.getOrNull() ?: return
            val f = focusedBounds()
            when {
                f != null && f.contains(target.centerX(), target.centerY()) -> { key(KeyEvent.KEYCODE_DPAD_CENTER); return }
                f == null || f.centerY() < target.top -> key(KeyEvent.KEYCODE_DPAD_DOWN)
                f.centerY() > target.bottom -> key(KeyEvent.KEYCODE_DPAD_UP)
                f.centerX() < target.centerX() -> key(KeyEvent.KEYCODE_DPAD_RIGHT)
                else -> key(KeyEvent.KEYCODE_DPAD_LEFT)
            }
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    /** Scrolls the main list or grid down [times] steps the way a person would, then back up. */
    fun scroll(times: Int) {
        if (isTv) {
            key(KeyEvent.KEYCODE_DPAD_DOWN, times, 120)
            key(KeyEvent.KEYCODE_DPAD_UP, times, 120)
            return
        }
        val list = device.findObjects(By.scrollable(true).pkg(PKG))
            .maxByOrNull { o -> runCatching { o.visibleBounds.let { it.width() * it.height() } }.getOrDefault(0) }
            ?: fail("Nothing to scroll")
        list.setGestureMargin(device.displayHeight / 8)
        repeat(times) { list.fling(Direction.DOWN) }
        repeat(times) { list.fling(Direction.UP) }
    }

    /** Scrolls the guide grid: down the channels, then forward in time and back. */
    fun scrollGuide(times: Int) {
        if (isTv) {
            key(KeyEvent.KEYCODE_DPAD_DOWN, times, 120)
            key(KeyEvent.KEYCODE_DPAD_RIGHT, times / 2, 120)
            key(KeyEvent.KEYCODE_DPAD_LEFT, times / 2, 120)
            key(KeyEvent.KEYCODE_DPAD_UP, times, 120)
            return
        }
        scroll(times)
    }

    fun launchIntent(): Intent = checkNotNull(
        instrumentation.context.packageManager.getLaunchIntentForPackage(PKG)
            ?: instrumentation.context.packageManager.getLeanbackLaunchIntentForPackage(PKG),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
