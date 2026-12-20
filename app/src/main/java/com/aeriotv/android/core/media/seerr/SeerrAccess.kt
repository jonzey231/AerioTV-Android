package com.aeriotv.android.core.media.seerr

import com.aeriotv.android.core.profiles.ProfileRole

/** Who may use the request server: everyone but a Kids profile, which never sees a request prompt. */
object SeerrAccess {
    fun visible(setup: SeerrSetup?, role: ProfileRole?): SeerrSetup? =
        setup.takeIf { role != ProfileRole.Child }
}
