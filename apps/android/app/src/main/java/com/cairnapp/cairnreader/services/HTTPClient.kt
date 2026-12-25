package com.cairnapp.cairnreader.services

import com.cairnapp.cairnreader.models.HttpError
import com.cairnapp.cairnreader.models.NetworkError
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

/** One request against the configured server. */
data class HTTPRequest(
    val method: Method,
    /** Server-relative, e.g. `/api/v1/content/user/{id}`. */
    val path: String,
    val query: List<Pair<String, String>> = emptyList(),
    /** JSON, from [HTTPClient.encode]. */
    val body: String? = null,
    /** Extra headers, e.g. `Authorization`. */
    val headers: Map<String, String> = emptyMap(),
    /**
     * Idle timeout: the request fails with [NetworkError.Timeout] when no data arrives for this
     * long. Not a hard deadline. Null uses the client's.
     */
    val timeout: Duration? = null,
) {
    enum class Method { GET, POST, PUT, PATCH, DELETE }
}

/** The `{ data, meta }` wrapper around most API responses. */
@Serializable
data class Envelope<Value>(val data: Value)

/** The `{ data, pagination, meta }` wrapper around list and search responses. */
@Serializable
data class Page<Item>(val data: List<Item>, val pagination: Pagination) {
    @Serializable
    data class Pagination(
        /** Cursor for the next page; absent on the last page. */
        val cursor: String? = null,
        val hasMore: Boolean,
        val limit: Int,
    )
}

/**
 * Performs requests against the configured server. Transport failures (and success bodies that
 * cannot be decoded) throw [NetworkError]; a non-2xx answer throws [HttpError]. Cancelling the
 * caller cancels the request.
 */
class HTTPClient(val server: ServerConfig, private val client: OkHttpClient = defaultClient()) {
    /** Sends [request] and decodes the response body with [response]. */
    suspend fun <Value> send(request: HTTPRequest, response: DeserializationStrategy<Value>): Value =
        withContext(Dispatchers.Default) {
            val body = perform(request)
            try {
                json.decodeFromString(response, body)
            } catch (e: IllegalArgumentException) {
                // Also a value a type refused (a malformed date); SerializationException is one.
                throw NetworkError.UndecodableBody("${e::class.simpleName} for ${response.descriptor}")
            }
        }

    /** Sends [request] and ignores the response body. */
    suspend fun send(request: HTTPRequest) {
        perform(request)
    }

    private suspend fun perform(request: HTTPRequest): String {
        val call = client(request.timeout).newCall(makeRequest(request))
        val (status, body) = call.await()
        if (status !in 200..299) {
            val error = try {
                json.decodeFromString(ErrorBody.serializer(), body)
            } catch (_: SerializationException) {
                null
            }
            throw HttpError(status, error?.message ?: error?.error)
        }
        return body
    }

    private fun client(timeout: Duration?): OkHttpClient {
        if (timeout == null) return client
        val milliseconds = java.time.Duration.ofMillis(timeout.inWholeMilliseconds)
        // Shares the connection pool and dispatcher.
        return client.newBuilder()
            .connectTimeout(milliseconds).readTimeout(milliseconds).writeTimeout(milliseconds)
            .build()
    }

    private suspend fun makeRequest(request: HTTPRequest): Request {
        var url = server.url() + request.path
        if (request.query.isNotEmpty()) {
            url += request.query.joinToString("&", prefix = "?") { (name, value) ->
                "${encodeQuery(name)}=${encodeQuery(value)}"
            }
        }
        val builder = Request.Builder()
            // `ServerConfig` only saves URLs that parse.
            .url(requireNotNull(url.toHttpUrlOrNull()) { "Invalid request URL" })
            .method(request.method.name, body(request))
            .header("Accept", "application/json")
        request.headers.forEach { (name, value) -> builder.header(name, value) }
        return builder.build()
    }

    /** OkHttp insists on a body for these methods, so one without content is sent as empty. */
    private fun body(request: HTTPRequest): RequestBody? {
        if (request.body != null) return OneShotBody(request.body.toByteArray(), JSON_TYPE)
        return when (request.method) {
            HTTPRequest.Method.POST, HTTPRequest.Method.PUT, HTTPRequest.Method.PATCH -> OneShotBody(ByteArray(0))
            HTTPRequest.Method.GET, HTTPRequest.Method.DELETE -> null
        }
    }

    @Serializable
    private data class ErrorBody(val error: String? = null, val message: String? = null)

    companion object {
        /** How long a request without a timeout of its own waits for data, as `URLSession` does. */
        private val IDLE_TIMEOUT = 60.seconds
        private val JSON_TYPE = "application/json".toMediaType()

        /** The API's JSON: snake_case keys, and null for a missing value both ways. */
        @OptIn(ExperimentalSerializationApi::class)
        val json = Json {
            namingStrategy = JsonNamingStrategy.SnakeCase
            ignoreUnknownKeys = true
            explicitNulls = false
        }

        inline fun <reified Value> encode(value: Value): String = json.encodeToString(value)

        private fun defaultClient(): OkHttpClient {
            val timeout = java.time.Duration.ofMillis(IDLE_TIMEOUT.inWholeMilliseconds)
            return OkHttpClient.Builder().readTimeout(timeout).writeTimeout(timeout).build()
        }

        /**
         * Percent-encodes everything but RFC 3986 unreserved characters. `HttpUrl` leaves `+` raw
         * (base64 cursors and searches contain it) and Go reads it as a space.
         */
        private fun encodeQuery(text: String): String = buildString {
            for (byte in text.toByteArray()) {
                val char = byte.toInt().toChar()
                if (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in "-._~") {
                    append(char)
                } else {
                    append("%%%02X".format(byte))
                }
            }
        }
    }
}

/**
 * A body that OkHttp sends at most once. By default it sends a request again when the connection drops
 * before the answer, though the server may have handled it: a repeated token refresh is refused, which
 * signs the user out. Requests without a body are still sent again.
 */
private class OneShotBody(private val content: ByteArray, private val type: MediaType? = null) : RequestBody() {
    override fun contentType() = type
    override fun contentLength() = content.size.toLong()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) {
        sink.write(content)
    }
}

/** The status and body, read off the caller's thread; cancelling the coroutine cancels the call. */
private suspend fun Call.await(): Pair<Int, String> = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            val result = try {
                response.use { it.code to it.body.string() }
            } catch (e: IOException) {
                return onFailure(call, e)
            }
            continuation.resume(result)
        }

        override fun onFailure(call: Call, e: IOException) {
            // SocketTimeoutException is one.
            val error = if (e is InterruptedIOException) NetworkError.Timeout(e) else NetworkError.Unreachable(e)
            continuation.resumeWithException(error)
        }
    })
}
