package com.aeriotv.android.core.playback

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Util
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.mp4.AtomSizeTooSmallSniffFailure
import androidx.media3.extractor.mp4.IncorrectFragmentationSniffFailure
import androidx.media3.extractor.mp4.NoDeclaredBrandSniffFailure
import androidx.media3.extractor.mp4.UnsupportedBrandsSniffFailure
import com.aeriotv.android.core.debug.LogSanitizer
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Request
import okhttp3.Response

/**
 * Per-connection HTTP trace for the on-demand player (movies, episodes,
 * recordings), tag AerioTrace, prefix `[VOD-HTTP]`. Diagnostic only: it
 * observes the OkHttp call (an [EventListener], which cannot change a request)
 * and counts bytes in a pass-through [DataSource]; no header, timeout, retry,
 * or buffer is touched.
 *
 * One line per event, never per read:
 * - `req`: connection number, absolute file offset, Range sent, method,
 *   User-Agent product token, Accept-Encoding, whether the player is
 *   reopening after an error or a close, and the masked URL.
 * - `resp`: status, protocol, Content-Length, Content-Range, Accept-Ranges,
 *   Content-Type, Transfer-Encoding / Content-Encoding, redirects, whether a
 *   redirect changed host (hosts never printed), new or reused socket, and
 *   time to headers.
 * - `end`: bytes read on the connection, duration, and how it ended.
 * - `summary` on a playback error: every connection in order.
 * - `[VOD-PARSE]` on a PARSING_* error ([logParseFailure]): the cause chain,
 *   and for the last connection opened at offset 0 its status, Content-Type,
 *   Content-Length, and first 16 bytes, so one exported log shows whether the
 *   server sent media, an HTML/JSON page, or nothing.
 * URLs go through [LogSanitizer.maskStreamUrl]: no host, user, password,
 * token, id, or query value.
 */
@OptIn(UnstableApi::class)
class VodHttpTrace {

    private class Conn(
        val seq: Int,
        val position: Long,
        val requestedLength: Long,
        val startMs: Long,
        val maskedUrl: String,
    ) {
        @Volatile var status: Int = 0
        // Written on the loader thread, read on the main thread by
        // logParseFailure; each is a single volatile publish of an immutable
        // value (head is always a fresh copy), so no lock is needed.
        @Volatile var contentType: String? = null
        @Volatile var contentLength: String? = null
        @Volatile var head: ByteArray? = null
        @Volatile var byte188: Int = -1
        @Volatile var expected: Long = C.LENGTH_UNSET.toLong()
        @Volatile var bytes: Long = 0L
        @Volatile var ended: String? = null
        @Volatile var detail: String = ""
    }

    private val seq = AtomicInteger(0)
    private val records = ArrayDeque<Conn>()
    private val pending = ConcurrentLinkedQueue<Conn>()

    /** OkHttp event listener factory for the VOD client. Read-only hooks. */
    val eventListenerFactory: EventListener.Factory = EventListener.Factory { CallTrace() }

    /** Wrap the player's upstream factory; http(s) opens are traced, local
     *  files pass through untouched. */
    fun wrap(upstream: DataSource.Factory): DataSource.Factory =
        DataSource.Factory { TracedSource(upstream.createDataSource()) }

    /** One line listing every connection so far, logged on a playback error. */
    fun logSummary(reason: String) {
        val list = synchronized(records) { records.toList() }
        if (list.isEmpty()) {
            Log.w(TAG, "[VOD-HTTP] summary on $reason: no HTTP connections")
            return
        }
        // Chunks keep each logcat line well under the 4 KB line cap.
        list.chunked(12).forEachIndexed { idx, chunk ->
            val body = chunk.joinToString(" | ") { c ->
                "#${c.seq} @${c.position} ${if (c.status > 0) c.status else "-"} " +
                    "${c.bytes}B ${if (c.ended == null) "open" else c.detail}"
            }
            val part = if (list.size > 12) " part ${idx + 1}/${(list.size + 11) / 12}" else ""
            Log.w(TAG, "[VOD-HTTP] summary on $reason$part (${list.size} conn): $body")
        }
    }

    /** The newest connection that opened at offset 0: the one whose first
     *  bytes the extractor sniffed (or, for HLS, the newest playlist or
     *  segment fetched whole). */
    private fun lastHeadConn(): Conn? = synchronized(records) {
        records.lastOrNull { it.position == 0L }
    }

    // ---- data source side: offsets, bytes, how each connection ended ----

    private fun begin(spec: DataSpec): Conn {
        val c = Conn(
            seq.incrementAndGet(), spec.position, spec.length, SystemClock.elapsedRealtime(),
            LogSanitizer.maskStreamUrl(spec.uri.toString()),
        )
        synchronized(records) {
            records.addLast(c)
            while (records.size > MAX_RECORDS) records.removeFirst()
        }
        pending.add(c)
        return c
    }

    private fun previousOf(c: Conn): Conn? = synchronized(records) {
        val i = records.indexOf(c)
        if (i > 0) records[i - 1] else null
    }

    private fun end(c: Conn, how: String) {
        if (c.ended != null) return
        c.ended = how.substringBefore(' ')
        c.detail = how.take(90)
        pending.remove(c)
        val dur = SystemClock.elapsedRealtime() - c.startMs
        val exp = if (c.expected >= 0) c.expected.toString() else "unknown"
        Log.i(
            TAG,
            "[VOD-HTTP] end #${c.seq} @${c.position} read=${c.bytes} expected=$exp dur=${dur}ms how=$how",
        )
    }

    private fun describe(t: Throwable): String {
        // Masked BEFORE the cut, so a truncated host can never survive.
        val msg = t.message?.let { LogSanitizer.maskNetworkText(it).take(160) } ?: ""
        val cause = t.cause?.let { cause ->
            val cm = cause.message?.let { LogSanitizer.maskNetworkText(it).take(120) } ?: ""
            " cause=${cause.javaClass.simpleName}: $cm"
        } ?: ""
        return "${t.javaClass.simpleName}: $msg$cause"
    }

    private inner class TracedSource(private val inner: DataSource) : DataSource {
        private var conn: Conn? = null

        // First-bytes capture for an open at offset 0: up to HEAD_BYTES copied
        // out of the player's own read buffers, plus the byte at TS_SECOND_SYNC
        // if the reads pass it. Loader thread only; published through Conn.
        private var headBuf: ByteArray? = null

        override fun open(dataSpec: DataSpec): Long {
            val scheme = dataSpec.uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") {
                conn = null
                return inner.open(dataSpec)
            }
            val c = begin(dataSpec)
            conn = c
            headBuf = null
            try {
                val len = inner.open(dataSpec)
                c.expected = len
                noteResponse(c, dataSpec)
                return len
            } catch (t: Throwable) {
                end(c, "open-failed ${describe(t)}")
                throw t
            } finally {
                pending.remove(c)
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val c = conn ?: return inner.read(buffer, offset, length)
            val n = try {
                inner.read(buffer, offset, length)
            } catch (t: Throwable) {
                end(c, "error ${describe(t)}")
                throw t
            }
            if (n > 0) {
                captureHead(c, buffer, offset, n)
                c.bytes += n
            } else if (n == C.RESULT_END_OF_INPUT) {
                if (headBuf != null && c.bytes == 0L) c.head = ByteArray(0)
                val exp = c.expected
                when {
                    exp < 0 -> end(c, "eof (length unknown)")
                    c.bytes >= exp -> end(c, "eof-complete")
                    else -> end(c, "premature-eof expected=$exp got=${c.bytes} short=${exp - c.bytes}")
                }
            }
            return n
        }

        private fun noteResponse(c: Conn, spec: DataSpec) {
            // Headers the open already received; a map lookup, no I/O.
            runCatching {
                val h = inner.responseHeaders
                c.contentType = headerOf(h, "Content-Type")
                c.contentLength = headerOf(h, "Content-Length")
            }
            if (spec.position == 0L) headBuf = ByteArray(HEAD_BYTES)
        }

        private fun captureHead(c: Conn, buffer: ByteArray, offset: Int, n: Int) {
            val buf = headBuf ?: return
            val start = c.bytes
            if (start < HEAD_BYTES) {
                val take = minOf(n.toLong(), HEAD_BYTES - start).toInt()
                System.arraycopy(buffer, offset, buf, start.toInt(), take)
                c.head = buf.copyOf(start.toInt() + take)
            }
            if (start <= TS_SECOND_SYNC && start + n > TS_SECOND_SYNC) {
                c.byte188 = buffer[offset + (TS_SECOND_SYNC - start).toInt()].toInt() and 0xFF
            }
            // Past both marks: stop looking for the rest of this connection.
            if (start + n > TS_SECOND_SYNC) headBuf = null
        }

        override fun addTransferListener(transferListener: TransferListener) {
            inner.addTransferListener(transferListener)
        }

        override fun getUri(): Uri? = inner.uri

        override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders

        override fun close() {
            val c = conn
            conn = null
            headBuf = null
            try {
                inner.close()
            } finally {
                // Media3 closes for a seek, a new loadable, or a stop; the next
                // req line's offset says which.
                if (c != null) end(c, "closed-by-player")
            }
        }
    }

    // ---- OkHttp side: what went on the wire and what came back ----

    private fun claim(request: Request): Conn? {
        val start = request.header("Range")
            ?.substringAfter("bytes=", "")
            ?.substringBefore('-')
            ?.toLongOrNull() ?: 0L
        val match = pending.firstOrNull { it.position == start } ?: pending.firstOrNull()
        if (match != null) pending.remove(match)
        return match
    }

    private inner class CallTrace : EventListener() {
        private var conn: Conn? = null
        private var callStartMs = 0L
        private var newSocket = false
        private var redirects = 0
        private var requestLogged = false

        override fun callStart(call: Call) {
            callStartMs = SystemClock.elapsedRealtime()
            conn = claim(call.request())
        }

        override fun connectStart(
            call: Call,
            inetSocketAddress: java.net.InetSocketAddress,
            proxy: java.net.Proxy,
        ) {
            newSocket = true
        }

        override fun requestHeadersEnd(call: Call, request: Request) {
            if (requestLogged) return
            requestLogged = true
            val c = conn
            val id = c?.let { "#${it.seq}" } ?: "#?"
            val prev = c?.let { previousOf(it) }
            val reopen = when {
                prev == null -> "first"
                prev.ended == "error" || prev.ended == "open-failed" || prev.ended == "premature-eof" ->
                    "after-error"
                prev.ended == "closed-by-player" -> "after-close"
                prev.ended == null -> "while-#${prev.seq}-open"
                else -> "after-eof"
            }
            val contiguous = if (prev != null && c != null && c.position == prev.position + prev.bytes) {
                " contiguous"
            } else {
                ""
            }
            val ua = request.header("User-Agent")?.substringBefore(' ')?.take(40) ?: "none"
            Log.i(
                TAG,
                "[VOD-HTTP] req $id @${c?.position ?: "?"} len=${c?.requestedLength?.takeIf { it >= 0 } ?: "open"} " +
                    "${request.method} range=${request.header("Range") ?: "none"} " +
                    "ae=${request.header("Accept-Encoding") ?: "none"} conn-hdr=${request.header("Connection") ?: "none"} " +
                    "ua=$ua reopen=$reopen$contiguous url=${LogSanitizer.maskStreamUrl(call.request().url.toString())}",
            )
        }

        override fun responseHeadersEnd(call: Call, response: Response) {
            if (response.code in 300..399 && response.header("Location") != null) {
                redirects++
                return
            }
            val c = conn
            if (c != null) c.status = response.code
            val hostChanged = redirects > 0 && response.request.url.host != call.request().url.host
            val proto = when (response.protocol.toString()) {
                "http/1.0" -> "h1.0"
                "http/1.1" -> "h1"
                "h2", "h2_prior_knowledge" -> "h2"
                else -> response.protocol.toString()
            }
            val extra = buildString {
                response.header("Transfer-Encoding")?.let { append(" te=").append(it) }
                response.header("Content-Encoding")?.let { append(" ce=").append(it) }
                response.header("Connection")?.let { append(" conn-hdr=").append(it) }
            }
            Log.i(
                TAG,
                "[VOD-HTTP] resp ${c?.let { "#${it.seq}" } ?: "#?"} ${response.code} $proto " +
                    "cl=${response.header("Content-Length") ?: "none"} " +
                    "cr=${response.header("Content-Range") ?: "none"} " +
                    "ar=${response.header("Accept-Ranges") ?: "none"} " +
                    "ct=${response.header("Content-Type") ?: "none"}$extra " +
                    "redirects=$redirects${if (hostChanged) " host-changed" else ""} " +
                    "socket=${if (newSocket) "new" else "reused"} " +
                    "headers=${SystemClock.elapsedRealtime() - callStartMs}ms",
            )
        }
    }

    companion object {
        private const val TAG = "AerioTrace"
        private const val MAX_RECORDS = 64
        private const val HEAD_BYTES = 16
        private const val TS_SECOND_SYNC = 188L
        private const val MAX_CAUSES = 6

        private val PARSING_CODES = setOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        )

        /**
         * `[VOD-PARSE]` lines for a PARSING_* playback error; any other error
         * returns at once. Diagnostic only: never throws, changes nothing.
         * Runs on the main thread; the connection fields it reads were
         * published by the loader thread through volatile writes.
         */
        fun logParseFailure(player: Player, error: PlaybackException, screenKind: String) {
            if (error.errorCode !in PARSING_CODES) return
            runCatching { writeParseFailure(player, error, screenKind) }
                .onFailure { Log.w(TAG, "[VOD-PARSE] diagnostics failed: ${it.javaClass.simpleName}") }
        }

        private fun writeParseFailure(player: Player, error: PlaybackException, screenKind: String) {
            val local = player.currentMediaItem?.localConfiguration
            val rawUrl = local?.uri?.toString()
            val source = local?.let {
                if (Util.inferContentTypeForUriAndMimeType(it.uri, it.mimeType) == C.CONTENT_TYPE_HLS) {
                    "hls"
                } else {
                    "progressive"
                }
            } ?: "unknown"
            Log.w(
                TAG,
                "[VOD-PARSE] ${error.errorCodeName} kind=${kindOf(rawUrl)} screen=$screenKind " +
                    "source=$source url=${LogSanitizer.maskStreamUrl(rawUrl)}",
            )

            // Cause chain, outermost first; the guard stops a self-referencing chain.
            var t: Throwable? = error
            var i = 0
            val seen = HashSet<Throwable>()
            while (t != null && i < MAX_CAUSES && seen.add(t)) {
                i++
                Log.w(TAG, "[VOD-PARSE] cause $i ${t.javaClass.simpleName}: ${clean(t.message)}")
                if (t is UnrecognizedInputFormatException) {
                    // t.uri is deliberately not printed; the masked URL is above.
                    val sniff = t.sniffFailures.joinToString(", ") { describeSniff(it) }
                    Log.w(TAG, "[VOD-PARSE] sniff-failures ${if (sniff.isEmpty()) "none" else sniff}")
                }
                if (t is ParserException) {
                    Log.w(
                        TAG,
                        "[VOD-PARSE] parser malformed=${t.contentIsMalformed} dataType=${t.dataType}",
                    )
                }
                t = t.cause
            }

            val trace = forPlayer(player)
            val c = trace?.lastHeadConn()
            if (c == null) {
                // Local file:// recordings and adopted players without a trace land here.
                Log.w(TAG, "[VOD-PARSE] head none (no HTTP open at offset 0 traced)")
                return
            }
            val head = c.head
            val label = guess(head, c.byte188)
            val hex = when {
                head == null -> "not-read"
                head.isEmpty() -> "empty"
                // A JSON body can open with a credential field; its label is enough.
                label == "json" -> "withheld"
                else -> head.joinToString("") { String.format(java.util.Locale.US, "%02X", it) }
            }
            val exp = if (c.expected >= 0) c.expected.toString() else "unknown"
            Log.w(
                TAG,
                "[VOD-PARSE] head #${c.seq} @0 status=${if (c.status > 0) c.status else "-"} " +
                    "ct=${clean(c.contentType ?: "none")} cl=${c.contentLength ?: "none"} " +
                    "open-len=$exp read=${c.bytes} first16=$hex guess=$label " +
                    "url=${c.maskedUrl}",
            )
        }

        /** Item kind from the playback URL's route words (the screen does not
         *  pass its movie / episode / recording classification here). */
        private fun kindOf(rawUrl: String?): String {
            val u = rawUrl?.lowercase() ?: return "unknown"
            return when {
                u.startsWith("file:") || u.startsWith("content:") -> "local-recording"
                "/recordings/" in u -> "recording"
                "/timeshift/" in u || "/proxy/catchup/" in u -> "catchup"
                "/episode" in u || "/series/" in u -> "episode"
                "/movie" in u -> "movie"
                else -> "unknown"
            }
        }

        private fun clean(text: String?): String {
            if (text.isNullOrEmpty()) return ""
            return LogSanitizer.redact(LogSanitizer.maskNetworkText(text)).take(300)
        }

        private fun describeSniff(f: SniffFailure): String = when (f) {
            is UnsupportedBrandsSniffFailure ->
                "UnsupportedBrands(major=${fourCc(f.majorBrand)} compatible=" +
                    "${f.compatibleBrands.asList().joinToString("/") { fourCc(it) }})"
            is AtomSizeTooSmallSniffFailure ->
                "AtomSizeTooSmall(type=${fourCc(f.atomType)} size=${f.atomSize} min=${f.minimumHeaderSize})"
            is IncorrectFragmentationSniffFailure ->
                "IncorrectFragmentation(fileIsFragmented=${f.fileIsFragmented})"
            is NoDeclaredBrandSniffFailure -> "NoDeclaredBrand"
            else -> f.javaClass.simpleName
        }

        private fun fourCc(v: Int): String {
            val chars = CharArray(4) { k -> ((v ushr (24 - 8 * k)) and 0xFF).toChar() }
            return if (chars.all { it.code in 0x20..0x7E }) String(chars) else "0x%08X".format(v)
        }

        /** A short label for what the first bytes look like. */
        private fun guess(head: ByteArray?, byte188: Int): String {
            if (head == null) return "no-bytes-read"
            if (head.isEmpty()) return "no-body"
            fun u(k: Int) = if (k < head.size) head[k].toInt() and 0xFF else -1
            if (u(0) == 0x1A && u(1) == 0x45 && u(2) == 0xDF && u(3) == 0xA3) return "matroska/ebml"
            if (head.size >= 8 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp") return "mp4"
            if (u(0) == 0x47) {
                return when (byte188) {
                    0x47 -> "mpeg-ts"
                    -1 -> "mpeg-ts?(byte188-not-read)"
                    else -> "mpeg-ts?(no-sync-at-188)"
                }
            }
            // Skip a UTF-8 byte order mark and leading whitespace for text checks.
            var k = if (u(0) == 0xEF && u(1) == 0xBB && u(2) == 0xBF) 3 else 0
            while (k < head.size && u(k) in setOf(0x20, 0x09, 0x0A, 0x0D)) k++
            val text = String(head, k, head.size - k, Charsets.ISO_8859_1)
            return when {
                text.startsWith("#EXTM3U") -> "hls-playlist"
                text.startsWith("<") -> "text/html-or-xml"
                text.startsWith("{") || text.startsWith("[") -> "json"
                else -> "unknown"
            }
        }

        // The phone mini (PhoneVodMini) hands a running player to a new
        // screen; the trace stays with the player that owns the factory.
        private val byPlayer = WeakHashMap<Player, VodHttpTrace>()

        fun attach(player: Player, trace: VodHttpTrace) {
            synchronized(byPlayer) { if (!byPlayer.containsKey(player)) byPlayer[player] = trace }
        }

        fun forPlayer(player: Player): VodHttpTrace? = synchronized(byPlayer) { byPlayer[player] }
    }
}

/** Case-insensitive header lookup; OkHttp lowercases names, others may not. */
private fun headerOf(headers: Map<String, List<String>>, name: String): String? =
    headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
