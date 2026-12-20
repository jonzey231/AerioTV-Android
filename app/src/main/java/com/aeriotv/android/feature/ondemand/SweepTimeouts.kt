package com.aeriotv.android.feature.ondemand

/**
 * How the catalog refresh treats a group whose page timed out.
 *
 * Measured on the Chromecast (2026-12-18): two Dispatcharr groups answered no page within the
 * 60 s request timeout. Each was tried three times with backoff (over three minutes a group),
 * and because a failed page kept the refresh open, every launch resumed it and the "Updating"
 * line stayed up all day. A server that took 60 s without answering will not answer a second
 * later, so a timed-out group is now tried once per refresh and then set aside for that refresh:
 * its stored titles are kept, the rest of the refresh can finish, and the next refresh tries it
 * once more.
 */
object SweepTimeouts {

    /** A page that ran out of time (the request, the socket or the connect), anywhere in the cause chain. */
    fun isTimeout(t: Throwable): Boolean =
        generateSequence(t) { it.cause?.takeIf { cause -> cause !== it } }.take(8).any {
            it is io.ktor.client.plugins.HttpRequestTimeoutException ||
                it is io.ktor.client.network.sockets.ConnectTimeoutException ||
                it is io.ktor.client.network.sockets.SocketTimeoutException ||
                it is java.net.SocketTimeoutException
        }

    /** The lane's failure count after a failed page: a timeout gives the lane up for this refresh at once. */
    fun failuresAfter(previous: Int, timedOut: Boolean, giveUpAt: Int): Int =
        if (timedOut) maxOf(previous + 1, giveUpAt) else previous + 1
}

/** Thrown by the page fetch when the page timed out, so the lane is set aside without more tries. */
class LanePageTimedOut(cause: Throwable) : Exception(cause)
