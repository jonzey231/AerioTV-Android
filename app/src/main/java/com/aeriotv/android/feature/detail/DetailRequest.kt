package com.aeriotv.android.feature.detail

import com.aeriotv.android.core.media.state.TitleAction

/**
 * What a playlist title's page shows for its request to the media server: something to press
 * while it can be asked for, then a badge and a status card while it is on its way.
 */
data class DetailRequestParts(val badge: String?, val status: DetailStatus?, val action: DetailAction?) {
    companion object {
        val NONE = DetailRequestParts(null, null, null)

        /** [action] is null when there is no request server or the media server already has it. */
        fun of(action: TitleAction?, nowMs: Long, onRequest: () -> Unit): DetailRequestParts = when (action) {
            null -> NONE
            TitleAction.Request -> DetailRequestParts(
                badge = null,
                status = null,
                action = DetailAction(DetailCopy.GET, DetailIcon.REQUEST, accent = true, tvRow = true, onClick = onRequest),
            )
            else -> DetailRequestParts(DetailCopy.statusBadge(action), DetailCopy.statusCard(action, nowMs), null)
        }
    }
}
