package com.aeriotv.android.feature.mediaserver

/**
 * The "one account or one each" setting. It covers every media server, so with Emby connected it
 * no longer names Plex alone. The same words on Apple and Roku.
 */
internal object ProfileAccountsText {
    fun title(emby: Boolean) =
        if (emby) "Separate media server account for each profile" else "Separate Plex account for each profile"

    fun note(perProfile: Boolean, emby: Boolean) = when {
        emby && perProfile -> "Each profile signs in to your media servers on its own, with its own watch history."
        emby -> "All profiles use the same media server sign-ins."
        perProfile -> "Each profile signs in to Plex on its own, with its own watch history."
        else -> "All profiles use the same Plex sign-in."
    }
}
