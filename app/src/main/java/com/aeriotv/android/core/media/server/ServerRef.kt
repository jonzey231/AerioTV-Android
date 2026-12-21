package com.aeriotv.android.core.media.server

/** The kinds of media server AerioTV can sign in to, with the name people see. */
enum class ServerKind(val label: String, private val tagPrefix: String) {
    PLEX("Plex", ServerRef.PLEX_TAG),
    EMBY("Emby", "emby-");

    companion object {
        /** The kind a [ServerRef] tag belongs to; null for a tag no kind claims. */
        fun ofTag(tag: String): ServerKind? = when {
            tag == ServerRef.PLEX_TAG -> PLEX
            else -> entries.firstOrNull { it != PLEX && tag.startsWith(it.tagPrefix) }
        }

        /** The kind named [label] ("Plex", "Emby"); null for any other. */
        fun ofLabel(label: String): ServerKind? = entries.firstOrNull { it.label == label }
    }
}

/**
 * One id for a server title across every server signed in on this device. A Plex title keeps the
 * server's own rating key, exactly as it was stored before a second server could be signed in, so
 * nothing stored for Plex moves. Any other server's title is "<tag>:<ratingKey>", the tag being that
 * session's [MediaServerSession.serverId] (for example "emby-<id>"), which never holds a colon.
 *
 * Everything stored about a server title (library rows, links, Continue Watching, marks, the
 * player's video id) uses this "global key". A session only ever sees its own rating key.
 */
object ServerRef {
    /** The tag of the Plex server. One Plex server is signed in at a time. */
    const val PLEX_TAG = "plex"

    private const val SEP = ':'

    /** The tag of [session]'s titles. */
    fun tag(session: MediaServerSession): String =
        if (session.kind == ServerKind.PLEX) PLEX_TAG else session.serverId.also { require(SEP !in it) { "server id holds ':'" } }

    /** The global key of [ratingKey] on the server tagged [tag]. */
    fun global(tag: String, ratingKey: String): String {
        require(SEP !in tag) { "server tag holds ':'" }
        return if (tag == PLEX_TAG) ratingKey else "$tag$SEP$ratingKey"
    }

    fun global(session: MediaServerSession, ratingKey: String): String = global(tag(session), ratingKey)

    /** The tag of the server a global key belongs to. */
    fun tagOf(key: String): String = if (SEP in key) key.substringBefore(SEP) else PLEX_TAG

    /** The server's own rating key inside a global key. */
    fun local(key: String): String = if (SEP in key) key.substringAfter(SEP) else key

    /** The kind of server a global key belongs to, or null when no kind claims its tag. */
    fun kindOf(key: String): ServerKind? = ServerKind.ofTag(tagOf(key))

    /**
     * The order copies of one title are offered in: by the server's name, then by tag, so the same
     * title always lists its servers the same way.
     */
    val order: Comparator<String> = compareBy<String>({ kindOf(it)?.label ?: tagOf(it) }, { tagOf(it) }, { it })
}
