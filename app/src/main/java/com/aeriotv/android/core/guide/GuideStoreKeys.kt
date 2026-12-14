package com.aeriotv.android.core.guide

/**
 * Every key a channel's cached programmes can be stored under. The cache is
 * mixed: a full refresh saves rows under the canonical guide key, while the day
 * walk saves them as the grid sends them, under a tvg-id or the channel's
 * uuid. A read by the canonical key alone missed 18,600 of the 65,000 rows on
 * screen (2026-12-14).
 */
fun guideStoreKeys(channelId: String, url: String, tvgId: String, declaredTvgId: String = ""): List<String> =
    listOf(
        if (channelId.startsWith("disp:")) channelId else "m3u:" + sha1Hex(url.trim()),
        tvgId,
        declaredTvgId,
        if (channelId.startsWith("disp:")) channelId.removePrefix("disp:") else "",
    ).filter { it.isNotBlank() }.distinct()
