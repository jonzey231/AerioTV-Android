package com.aeriotv.android.feature.mediaserver

/** Which version of the setup step "Movies and TV from your own servers" a new device gets. */
enum class ServerStepKind {
    /** Not shown: a child-only device, or this device is signed in already. */
    Hidden,
    /** Nothing set up yet: the optional Plex sign-in, with Skip for Now. */
    Offer,
    /** Another device set the household up: only the sign-in is left. */
    Finish,
}

object ServerSetupRule {
    fun kind(childOnly: Boolean, signedInHere: Boolean, householdUsesPlex: Boolean): ServerStepKind = when {
        childOnly || signedInHere -> ServerStepKind.Hidden
        householdUsesPlex -> ServerStepKind.Finish
        else -> ServerStepKind.Offer
    }

    /** "Does everyone use the same Plex account?" only means something with two or more adults. */
    fun asksAboutAccounts(adultProfiles: Int): Boolean = adultProfiles >= 2
}

/** Where the request server search stands, after the Plex sign-in. */
sealed interface RequestFind {
    data object Idle : RequestFind
    data object Looking : RequestFind
    data class Found(val url: String) : RequestFind
    data object NotFound : RequestFind
    data object Connected : RequestFind
}

/** The step's words, shared by phone and TV. */
object ServerSetupCopy {
    const val TITLE = "Movies and TV from your own servers"
    const val BODY = "Sign in to Plex, Emby or Jellyfin to watch your own libraries next to your playlist, and to " +
        "request movies and shows. You can do this later in Settings."
    const val FINISH_TITLE = "Sign in to finish"
    fun finishBody(serverName: String?): String =
        if (serverName.isNullOrBlank()) "Your home uses Plex. Sign in to finish setting up this device."
        else "Your home uses Plex on $serverName. Sign in to finish setting up this device."

    const val SIGN_IN = "Sign In to Plex"
    const val SIGN_IN_EMBY = "Sign In to Emby"
    const val SIGN_IN_JELLYFIN = "Sign In to Jellyfin"
    /** On the finished screen, for each server not signed in to yet. */
    fun signInAlso(kind: String) = "Also Sign In to $kind"
    const val SKIP = "Skip for Now"
    const val CANCEL = "Cancel"
    const val CODE_HINT = "On any device, go to plex.tv/link and enter this code."
    const val QR_HINT = "Or scan to open plex.tv/link on your phone."
    const val CHOOSE_SERVER = "Choose a server"
    const val DONE_TITLE = "You're set up"
    const val DONE = "Done"

    const val REQUESTS = "Requests"
    const val LOOKING = "Looking for a request server on your network..."
    fun found(url: String) = "Found a request server at $url."
    const val USE_IT = "Use It"
    fun connected(kind: String) = "Requests are on. Signed in with your $kind account."
    fun password(kind: String) = "$kind Password"
    fun passwordNote(kind: String) = "Signs in with your $kind account. The password is sent once and never kept."
    const val NOT_FOUND_PHONE = "No request server answered on your network. Enter its address to turn on requests, or skip."
    const val NOT_FOUND_TV = "No request server answered on your network. You can add it later in Settings, or from your phone."
    const val ADDRESS = "Request server address"
    const val CONNECT = "Connect"

    /** The answer covers every media server, so with one other than Plex it does not name Plex alone. */
    fun accountsQuestion(others: Boolean) =
        if (others) "Does everyone use the same media server account?" else "Does everyone use the same Plex account?"
    const val SAME = "Same Account"
    const val EACH_OWN = "Each Their Own"
}
