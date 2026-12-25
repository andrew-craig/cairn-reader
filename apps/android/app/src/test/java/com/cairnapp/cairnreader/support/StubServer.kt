package com.cairnapp.cairnreader.support

import com.cairnapp.cairnreader.services.HTTPClient
import com.cairnapp.cairnreader.services.ServerConfig
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

/**
 * A fake server: answers each request through [respond], on a thread of its own, and records what it
 * was sent. No request reaches the network.
 */
class StubServer(private val respond: (Request) -> Reply) {
    sealed interface Reply {
        data class Json(val status: Int, val body: String) : Reply
        data class Failure(val error: IOException) : Reply
    }

    /**
     * Answers requests in order with [replies]. A request beyond the last gets a transport failure
     * (`NetworkError.Unreachable`), so assert on [requests] or [paths] to catch extra requests.
     */
    constructor(vararg replies: Reply) : this(
        ConcurrentLinkedQueue(replies.toList()).let<_, (Request) -> Reply> { queue ->
            { queue.poll() ?: Reply.Failure(IOException("No reply left")) }
        },
    )

    val requests = CopyOnWriteArrayList<Request>()

    /** The idle timeout each request was sent with, in milliseconds. */
    val timeouts = CopyOnWriteArrayList<Int>()
    val paths: List<String> get() = requests.map { it.url.encodedPath }

    fun okHttpClient(): OkHttpClient = OkHttpClient.Builder()
        // A held reply (a test waiting on a pending request) must not hold up the others.
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = maxRequests })
        .addInterceptor(::intercept)
        .build()

    /** A client whose requests go here, for the default server. */
    fun client(server: ServerConfig = ServerConfig(InMemoryPreferences())) = HTTPClient(server, okHttpClient())

    private fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        requests += request
        timeouts += chain.readTimeoutMillis()
        return when (val reply = respond(request)) {
            is Reply.Json -> Response.Builder()
                .request(request).protocol(Protocol.HTTP_1_1).code(reply.status).message("")
                .body(reply.body.toResponseBody()).build()
            is Reply.Failure -> throw reply.error
        }
    }

    companion object {
        val offline = Reply.Failure(IOException("offline"))
        fun json(status: Int, body: String) = Reply.Json(status, body)
    }
}

val Request.bearer: String? get() = header("Authorization")

val Request.jsonBody: JsonObject
    get() {
        val text = Buffer().also { body?.writeTo(it) }.readUtf8()
        return if (text.isEmpty()) JsonObject(emptyMap()) else Json.decodeFromString(text)
    }

/** The query as decoded by a server. */
val Request.query: Map<String, String?>
    get() = url.queryParameterNames.associateWith { url.queryParameter(it) }

/** A JSON object from its text, to compare with [jsonBody]. */
fun jsonObject(text: String): JsonObject = Json.decodeFromString(text)
