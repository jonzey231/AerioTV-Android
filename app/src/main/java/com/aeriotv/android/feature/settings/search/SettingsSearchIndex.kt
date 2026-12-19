// SettingsSearchIndex.kt
//
// The Settings search index: every settings page and the rows on it, with a
// few synonyms people actually type ("refresh rate", "surround", "dark").
// Hand-maintained like the section canon in SettingsRoute.kt: a new row on a
// page should get an entry here too. Pure, so the ranking is unit tested.

package com.aeriotv.android.feature.settings.search

import com.aeriotv.android.feature.settings.SettingsRoute
import com.aeriotv.android.feature.settings.SettingsSection

/** Which form factors show a row. */
enum class SearchPlatform { Any, Tv, Touch }

data class SettingsSearchEntry(
    val title: String,
    /** The page it lives on, shown under the title ("Player > Display"). */
    val location: String,
    val target: SettingsRoute,
    val keywords: List<String> = emptyList(),
    val platform: SearchPlatform = SearchPlatform.Any,
    /** True for the page itself, so "Player" lists the page above its rows. */
    val isPage: Boolean = false,
) {
    /** Stable LazyColumn key. */
    val key: String get() = "$location/$title"
}

object SettingsSearchIndex {

    private fun page(section: SettingsSection, vararg keywords: String, platform: SearchPlatform = SearchPlatform.Any) =
        SettingsSearchEntry(
            title = section.title,
            location = "Settings",
            target = SettingsRoute.Section(section),
            keywords = keywords.toList(),
            platform = platform,
            isPage = true,
        )

    private fun row(
        section: SettingsSection,
        group: String,
        title: String,
        vararg keywords: String,
        platform: SearchPlatform = SearchPlatform.Any,
    ) = SettingsSearchEntry(
        title = title,
        location = if (group.isEmpty()) section.title else "${section.title} > $group",
        target = SettingsRoute.Section(section),
        keywords = keywords.toList(),
        platform = platform,
    )

    private val LIVE = SettingsSection.LiveTV
    private val PLAYER = SettingsSection.Player
    private val MOVIES = SettingsSection.MoviesAndTvShows
    private val DVR = SettingsSection.DvrSettings
    private val LOOK = SettingsSection.Appearance
    private val GENERAL = SettingsSection.General
    private val REMOTE = SettingsSection.RemoteControl
    private val SYNC = SettingsSection.Sync
    private val UPDATES = SettingsSection.AppUpdates
    private val DEV = SettingsSection.Developer
    private val RECOMMENDED = SettingsSection.RecommendedSettings

    val entries: List<SettingsSearchEntry> = listOf(
        // Pages
        SettingsSearchEntry("Playlists", "Settings", SettingsRoute.Playlists, listOf("server", "source", "m3u", "xtream", "dispatcharr", "add playlist", "provider"), isPage = true),
        page(LIVE, "guide", "epg", "channels"),
        page(PLAYER, "playback", "video"),
        page(MOVIES, "vod", "series", "library", "tmdb"),
        page(DVR, "recording", "record"),
        page(LOOK, "theme", "look"),
        page(GENERAL, "startup", "network"),
        page(RECOMMENDED, "optimize", "suggest", "recommend", "best", "tune"),
        page(REMOTE, "buttons", "keys", platform = SearchPlatform.Tv),
        page(SYNC, "backup", "drive", "google", "cloud"),
        page(UPDATES, "upgrade", "version", "release"),
        page(DEV, "debug", "logs", "diagnostics"),
        SettingsSearchEntry("About", "Settings", SettingsRoute.About, listOf("version", "licenses", "report an issue", "website", "what's new"), isPage = true),

        // Live TV
        row(LIVE, "Guide Layout", "Guide View", "epg", "layout"),
        row(LIVE, "Guide Layout", "List View", "channel list"),
        row(LIVE, "Guide Layout", "Default Live TV View", "start view", "guide or list"),
        row(LIVE, "Guide Presentation", "Program Info Button", "info"),
        row(LIVE, "Group Selection", "Group Selection", "categories", "groups"),
        row(LIVE, "Group Selection", "Swipe from Left Edge Opens Sidebar", "gesture", "sidebar", platform = SearchPlatform.Touch),
        row(LIVE, "List view", "Show Channel Logos", "logo", "icons"),
        row(LIVE, "List view", "Show Channel Numbers", "number"),
        row(LIVE, "List view", "Show Channel Names", "name"),
        row(LIVE, "List view", "Show Program Subtitles", "episode title"),
        row(LIVE, "List view", "Rounded List Logos and Artwork", "corners", "round"),
        row(LIVE, "Guide Layout", "Rounded Guide Logos", "corners", "round"),
        row(LIVE, "Guide Layout", "Rounded Program Cells", "corners", "round"),
        row(LIVE, "Badges", "Show Program Badges", "live", "new", "pills", "tags"),
        row(LIVE, "Badges", "Badge Types", "live", "new", "premiere"),
        row(LIVE, "Colors", "Color Programs by Category", "category colors", "tint", "sports", "movies"),
        row(LIVE, "Colors", "Add More Categories", "category", "palette"),
        row(LIVE, "Recently Watched", "Recently Watched", "history", "clear"),
        row(LIVE, "Display Scale", "Display Scale", "zoom", "size", "bigger", "smaller"),

        // Player
        row(PLAYER, "On-Screen Display", "Info Card", "overlay", "channel info"),
        row(PLAYER, "On-Screen Display", "Pop Up Info Card on Channel Change", "overlay", "zap"),
        row(PLAYER, "Live Rewind", "Pause & Rewind Live TV", "timeshift", "time shift", "pause live", "rewind"),
        row(PLAYER, "Live Rewind", "Rewind Up To", "timeshift", "depth"),
        row(PLAYER, "Live Rewind", "Keep Recent Channels Live", "timeshift"),
        row(PLAYER, "Playback", "Skip Without Controls", "skip", "seek", "forward", "back"),
        row(PLAYER, "Playback", "Buffer Size", "buffering", "stutter", "cache"),
        row(PLAYER, "Playback", "Auto-Recover Frozen Streams", "freeze", "frozen", "stall", "reload"),
        row(PLAYER, "Audio", "Surround Sound Passthrough", "5.1", "dolby", "ac3", "eac3", "receiver", "soundbar", "audio"),
        row(PLAYER, "Gestures", "Edge Slide for Brightness", "brightness", "gesture", platform = SearchPlatform.Touch),
        row(PLAYER, "Gestures", "Edge Slide for Volume", "volume", "gesture", platform = SearchPlatform.Touch),
        row(PLAYER, "Multiview", "Audio Focus Indicator", "multiview", "multi view", "pip"),
        row(PLAYER, "Multiview", "Padding Between Tiles", "multiview", "gap"),
        row(PLAYER, "Multiview", "Show Channel Logos", "multiview", "tiles", "logo"),
        row(PLAYER, "Multiview", "Logo Position", "multiview", "logo"),
        row(PLAYER, "Radio Mode", "Radio Mode by Default", "audio only", "radio"),
        row(PLAYER, "Display", "Match Content Resolution", "resolution", "upscale", "4k", "1080p", platform = SearchPlatform.Tv),
        row(PLAYER, "Display", "Match Frame Rate", "refresh rate", "hz", "judder", "24p", "afr", platform = SearchPlatform.Tv),
        row(PLAYER, "Display", "Startup Refresh Rate", "refresh rate", "hz", "50hz", "60hz", platform = SearchPlatform.Tv),

        // Movies & TV Shows
        row(MOVIES, "The Movie Database", "Use TMDB for Movies and TV Shows", "tmdb", "posters", "artwork", "metadata"),
        row(MOVIES, "The Movie Database", "TMDB API Key", "tmdb", "key"),
        row(MOVIES, "", "Refresh Library", "vod", "update library"),
        row(MOVIES, "Display Scale", "Display Scale", "zoom", "size", "posters"),

        // DVR
        row(DVR, "Default Recording Buffers", "Start Early (Pre-Roll)", "padding", "pre roll", "before"),
        row(DVR, "Default Recording Buffers", "End Late (Post-Roll)", "padding", "post roll", "after", "overtime"),
        row(DVR, "Recording Destination", "Default Destination", "server", "local", "where"),
        row(DVR, "Storage Location", "Storage Location", "folder", "sd card", "usb", "disk"),
        row(DVR, "Danger Zone", "Delete All Local Recordings", "remove", "clear", "storage"),

        // Appearance
        row(LOOK, "Color Theme", "Color Theme", "theme", "colors"),
        row(LOOK, "Light and Dark Mode", "Mode", "dark mode", "light mode", "night", "true black", "oled"),
        row(LOOK, "Accent", "Accent Color", "accent", "highlight"),
        row(LOOK, "Text Size", "Text Size", "font", "bigger", "smaller", "accessibility"),
        row(LOOK, "Subtext Size", "Subtext Size", "font", "small text"),
        row(LOOK, "Text Contrast", "Text Contrast", "readability", "accessibility"),
        row(LOOK, "Time Format", "Time Format", "24 hour", "12 hour", "clock"),

        // General
        row(GENERAL, "Startup", "Default Landing Tab", "start tab", "home", "launch"),
        row(GENERAL, "Startup", "Skip Loading Screen", "launch", "splash"),
        row(GENERAL, "Startup", "Resume Last Channel", "launch", "last channel", "mini player"),
        row(GENERAL, "Startup", "Auto-Rotate", "orientation", "landscape", "portrait", platform = SearchPlatform.Touch),
        row(GENERAL, "Refresh", "Background Refresh", "epg", "update", "playlist", "schedule"),
        row(GENERAL, "Refresh", "Interval", "refresh", "hours"),
        row(GENERAL, "Refresh", "Schedule", "refresh", "time of day"),
        row(GENERAL, "Network", "Request Timeout", "timeout", "slow", "connection"),
        row(GENERAL, "Network", "Max Retries", "retry", "connection"),

        // Remote Control (TV)
        row(REMOTE, "While Watching", "While Watching", "buttons", platform = SearchPlatform.Tv),
        row(REMOTE, "In the TV Guide", "In the TV Guide", "buttons", platform = SearchPlatform.Tv),
        row(REMOTE, "Play Channels In", "Play Channels In", "full screen", "mini player", platform = SearchPlatform.Tv),
        row(REMOTE, "Learned Buttons", "Learned Buttons", "custom", platform = SearchPlatform.Tv),
        row(REMOTE, "On-Screen Hints", "Show Remote Hints", "hints", platform = SearchPlatform.Tv),
        row(REMOTE, "Additional Buttons", "Exit Prompt Starts on Exit", "exit", "back", platform = SearchPlatform.Tv),

        // Sync
        row(SYNC, "Google Drive", "Drive Sync", "google", "backup", "cloud"),
        row(SYNC, "Google Drive", "Sync Now", "backup"),
        row(SYNC, "Google Drive", "Push to Drive", "upload", "backup"),
        row(SYNC, "Google Drive", "Pull from Drive", "download", "restore"),
        row(SYNC, "Dispatcharr Sync", "Dispatcharr Sync", "server sync"),
        row(SYNC, "Dispatcharr Sync", "Push to Dispatcharr", "upload"),
        row(SYNC, "Dispatcharr Sync", "Pull from Dispatcharr", "download", "restore"),
        row(SYNC, "Sync Categories", "Sync Categories", "what syncs"),
        row(SYNC, "Delete from Drive", "Clear Drive Data", "delete", "remove"),

        // Updates
        row(UPDATES, "", "Check for Updates", "upgrade", "new version"),

        // Developer
        row(DEV, "Logging", "Debug Logging", "logs", "debug"),
        row(DEV, "Log File", "View Log File", "logs"),
        row(DEV, "Log File", "Share Log File", "logs", "send", "export"),
        row(DEV, "Log File", "Delete All Logs", "logs", "clear"),
        row(DEV, "Streams", "Force HLS", "hls", "stream"),
        row(DEV, "Cast", "Transcode Video to HEVC (Test)", "chromecast", "cast", "hevc"),
        row(DEV, "Cast", "H.264 Transcode Profile", "chromecast", "cast"),
    )

    /**
     * Entries matching [query], best first. Empty for a blank query.
     *
     * Ranking: title starts with the query, then a word in the title starts
     * with it, then the title contains it, then a keyword or the page name
     * matches. Every word of a multi-word query must match somewhere.
     */
    fun search(
        query: String,
        isTv: Boolean,
        visible: (SettingsRoute) -> Boolean = { true },
        entries: List<SettingsSearchEntry> = this.entries,
    ): List<SettingsSearchEntry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val words = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return entries.asSequence()
            .filter {
                when (it.platform) {
                    SearchPlatform.Any -> true
                    SearchPlatform.Tv -> isTv
                    SearchPlatform.Touch -> !isTv
                }
            }
            .filter { visible(it.target) }
            .mapNotNull { e -> score(e, q, words)?.let { e to it } }
            .sortedWith(compareBy<Pair<SettingsSearchEntry, Int>> { it.second }
                .thenBy { if (it.first.isPage) 0 else 1 }
                .thenBy { it.first.title.length })
            .map { it.first }
            .distinctBy { it.key }
            .toList()
    }

    /** Lower is better; null means no match. */
    private fun score(e: SettingsSearchEntry, q: String, words: List<String>): Int? {
        val title = e.title.lowercase()
        val haystack = buildString {
            append(title).append(' ').append(e.location.lowercase())
            e.keywords.forEach { append(' ').append(it.lowercase()) }
        }
        if (words.any { it !in haystack }) return null
        val titleWords = title.split(Regex("[^a-z0-9.]+"))
        return when {
            title.startsWith(q) -> 0
            titleWords.any { it.startsWith(q) } -> 1
            title.contains(q) -> 2
            e.keywords.any { it.lowercase().startsWith(q) } -> 3
            else -> 4
        }
    }
}
