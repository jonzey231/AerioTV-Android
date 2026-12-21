package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.seerr.SeerrDownload
import com.aeriotv.android.core.media.seerr.SeerrStatus

/** The badge on a discovery poster: what the server has, what is asked for, or that it can be asked for. */
object DiscoverBadge {
    fun of(status: SeerrStatus, download: SeerrDownload?): String? = when (status) {
        SeerrStatus.AVAILABLE -> SourceBadge.SERVER
        SeerrStatus.PARTIALLY_AVAILABLE -> SourceBadge.PART_SERVER
        SeerrStatus.PENDING -> "Requested"
        SeerrStatus.PROCESSING -> if (download != null) "Downloading" else "Requested"
        SeerrStatus.UNKNOWN, SeerrStatus.DELETED -> "Request"
        SeerrStatus.BLOCKLISTED -> null
    }
}
