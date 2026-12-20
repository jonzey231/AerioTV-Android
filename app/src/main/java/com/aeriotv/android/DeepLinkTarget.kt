package com.aeriotv.android

/**
 * Resolved deep-link destination parsed from an `aeriotv://` Intent
 * (audit task #47). MainActivity captures the URI on launch / new-intent
 * and surfaces a [DeepLinkTarget] to [AerioTVNavHost]; the NavHost
 * navigates after the active playlist is ready and invokes the
 * consumed-callback to clear it.
 */
sealed interface DeepLinkTarget {
    /** Launch fullscreen player for [channelId] (matches M3UChannel.id). */
    data class Channel(val channelId: String) : DeepLinkTarget

    /** Launch movie detail screen for [movieUuid]. */
    data class Vod(val movieUuid: String) : DeepLinkTarget

    /**
     * Jump to a programme in the Live TV guide (parity: iOS
     * aerioJumpToGuideProgram, commit e3ccf439d). [channelId] is the
     * channel's guideMatchKey (the same key epgByChannel is keyed on, which
     * is also what an EPG search result carries), NOT M3UChannel.id.
     * [startMillis] is the programme's start time, used as the guide's
     * horizontal anchor column. Consumed idempotently in Navigation.kt's
     * MAIN route once a matching loaded channel exists; the consumer routes
     * to the Live TV tab, forces guide mode, resets the group filter to All,
     * and scrolls/focuses the program cell.
     */
    data class GuideProgram(val channelId: String, val startMillis: Long) : DeepLinkTarget

    /** GH #33 companion remote: AUTOPLAY a movie/episode on this TV -- straight
     *  into the VOD player (unlike [Vod], which lands on the detail screen). */
    data class VodPlay(val videoId: String, val isEpisode: Boolean) : DeepLinkTarget

    /** GH #33 companion remote: play a DVR recording / catch-up by its resolved
     *  playback URL on this TV. */
    data class RecordingPlay(val playbackUrl: String, val title: String) : DeepLinkTarget

    /**
     * Companion remote X (Logan 2026-09-12), Apple parity with
     * PlayerSession.shared.exit(): close whatever player is on top of the tab
     * shell so the TV lands back on Live TV instead of sitting on a stopped
     * player. The host already stopped playback before emitting this.
     */
    data object ExitPlayer : DeepLinkTarget

    /** Cast Connect multiview.open: the store is already staged; pop any
     *  player and open Multiview, as TV Play does. */
    data object OpenMultiview : DeepLinkTarget

    /**
     * Open the Settings tab directly on one page, for automated screenshots
     * (`aeriotv://settings/<page>`). [page] is the raw, lower-cased path
     * segment; the mapping to a [com.aeriotv.android.feature.settings.SettingsRoute]
     * lives in `settingsRouteForDeepLinkPage` so MainScaffold owns the
     * selection / stack decision. An unknown page falls back to the Settings
     * root. Kept in release builds: it opens a page the user can already
     * reach by hand, so it grants nothing extra.
     */
    data class Settings(val page: String) : DeepLinkTarget

    /** A receiver's "Set up from another device" QR code, scanned with the system camera (`aeriotv://setup?...`). */
    data class DeviceSetup(val link: String) : DeepLinkTarget

    /** A request that arrived, opened from its notification or home screen entry. */
    data class RequestedTitle(val tmdbId: Int, val isMovie: Boolean) : DeepLinkTarget
}

/**
 * The target of an `aeriotv://` link, or null for one this app does not open. [data] has the
 * aeriotv scheme; the `setup` host is MainActivity's own, since it checks the link's age first.
 */
internal fun deepLinkTargetOf(data: android.net.Uri): DeepLinkTarget? {
    val host = data.host?.lowercase() ?: return null
    val path = data.pathSegments?.firstOrNull()?.takeIf { it.isNotBlank() }
        // Screenshot deep link: a bare aeriotv://settings means the root.
        ?: (if (host == "settings") "root" else return null)
    return when (host) {
        "channel" -> DeepLinkTarget.Channel(path)
        "vod" -> DeepLinkTarget.Vod(path)
        "request" -> {
            val tmdbId = data.pathSegments?.getOrNull(1)?.toIntOrNull() ?: return null
            DeepLinkTarget.RequestedTitle(tmdbId, isMovie = path == "movie")
        }
        // Audit #47 Watch Next: resume playback directly (the launcher's
        // continue-watching row semantics), not the detail page.
        "vodplay" -> DeepLinkTarget.VodPlay(
            videoId = path,
            isEpisode = data.getQueryParameter("episode") == "1",
        )
        // Screenshot automation: open Settings on one page. Harmless in
        // release -- it only opens a page the user can already reach.
        "settings" -> DeepLinkTarget.Settings(path)
        "guide" -> {
            val start = data.getQueryParameter("start")?.toLongOrNull()
                ?: return null // no start time => cannot anchor; ignore
            DeepLinkTarget.GuideProgram(path, start)
        }
        else -> null
    }
}
