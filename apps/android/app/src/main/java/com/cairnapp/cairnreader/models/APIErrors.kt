package com.cairnapp.cairnreader.models

/**
 * The request could not be completed because the server could not be reached, did not answer in
 * time, or sent a success body that could not be read — as opposed to [HttpError], a definitive
 * answer from the server.
 *
 * Keep the two apart: offline logic (the outbox, sign-out on a rejected session) treats "couldn't
 * reach the server" as retryable and never as "the server said no".
 */
sealed class NetworkError(cause: Throwable?) :
    Exception("Unable to reach the server. Please try again later.", cause) {
    class Unreachable(cause: Throwable? = null) : NetworkError(cause)
    class Timeout(cause: Throwable? = null) : NetworkError(cause)

    /**
     * [reason] says what failed, for the log. The parser's exception is not kept as the cause, because
     * its message quotes the body, which can hold tokens.
     */
    class UndecodableBody(private val reason: String) : NetworkError(null) {
        override fun toString() = "${super.toString()} ($reason)"
    }
}

/**
 * The server answered with a non-2xx status. [status] lets callers tell a definitive rejection
 * (4xx) from a transient one (401, 5xx) without reading the message.
 */
data class HttpError(
    val status: Int,
    /** The server's `message` (or `error` code) from the error body, when it sent one. */
    val serverMessage: String?,
) : Exception(serverMessage ?: "The server returned an error ($status).")
