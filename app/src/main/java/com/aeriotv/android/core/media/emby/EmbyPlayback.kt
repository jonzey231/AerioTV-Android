package com.aeriotv.android.core.media.emby

import com.aeriotv.android.core.media.server.ServerFix
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerPlayback
import com.aeriotv.android.core.media.server.ServerRoute

object EmbyPlayback {
    fun fixFor(errorCode: Int, httpStatus: Int, alreadyTranscoding: Boolean): ServerFix? =
        ServerPlayback.fixFor(ServerKind.EMBY, errorCode, httpStatus, alreadyTranscoding)

    fun route(address: String): ServerRoute = ServerPlayback.route(address)
}
