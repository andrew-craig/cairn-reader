package com.cairnapp.cairnreader.services

import com.cairnapp.cairnreader.models.ExtractionFeedbackCategory
import com.cairnapp.cairnreader.models.ExtractionFeedbackRequest
import com.cairnapp.cairnreader.models.ExtractionFeedbackResponse
import com.cairnapp.cairnreader.models.HttpError
import com.cairnapp.cairnreader.models.NetworkError
import com.cairnapp.cairnreader.models.UserContentResponse
import com.cairnapp.cairnreader.services.HTTPRequest.Method
import com.cairnapp.cairnreader.support.Fixtures
import com.cairnapp.cairnreader.support.InMemoryPreferences
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.assertThrows
import com.cairnapp.cairnreader.support.bearer
import com.cairnapp.cairnreader.support.eventually
import com.cairnapp.cairnreader.support.jsonBody
import com.cairnapp.cairnreader.support.jsonObject
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.serializer
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val anyRequest = HTTPRequest(Method.GET, "/x")

class HTTPClientTests {
    @Test
    fun buildsRequestAndDecodes() = runTest {
        val server = StubServer(StubServer.json(200, Fixtures.feedback))

        val response = server.client().send(
            HTTPRequest(
                Method.PUT, "/api/v1/content/user/user-1/content-1/feedback",
                query = listOf("a" to "1", "b" to "two words"),
                body = HTTPClient.encode(ExtractionFeedbackRequest(listOf(ExtractionFeedbackCategory.LEAD_IMAGE))),
                headers = mapOf("Authorization" to "Bearer token"),
            ),
            serializer<Envelope<ExtractionFeedbackResponse>>(),
        )

        val request = server.requests.single()
        assertEquals("PUT", request.method)
        assertEquals(
            "https://cairnreader.app/api/v1/content/user/user-1/content-1/feedback?a=1&b=two%20words",
            request.url.toString(),
        )
        assertEquals("Bearer token", request.bearer)
        assertEquals("application/json", request.body?.contentType().toString())
        assertEquals(jsonObject("""{"categories":["lead_image"]}"""), request.jsonBody)
        assertEquals("content-1", response.data.contentId)
    }

    /** Base64 cursors contain `+`, which Go decodes as a space unless it is sent as `%2B`. */
    @Test
    fun plusInQueryIsPercentEncoded() = runTest {
        val server = StubServer(StubServer.json(200, ""))
        server.client().send(
            HTTPRequest(Method.GET, "/x", query = listOf("cursor" to "eyJ0Ijoi+/=", "q" to "a+b c")),
        )
        assertEquals("cursor=eyJ0Ijoi%2B%2F%3D&q=a%2Bb%20c", server.requests.single().url.encodedQuery)
    }

    @Test
    fun usesSavedServer() = runTest {
        val config = ServerConfig(InMemoryPreferences())
        assertTrue(config.setURL("cairn.example.com/"))
        val server = StubServer(StubServer.json(200, ""))

        server.client(config).send(HTTPRequest(Method.GET, "/health/live"))

        assertEquals("https://cairn.example.com/health/live", server.requests.single().url.toString())
        assertNull(server.requests.single().body)
    }

    @Test
    fun timeoutIsNetworkError() = runTest {
        val server = StubServer(StubServer.Reply.Failure(SocketTimeoutException()))
        assertThrows<NetworkError.Timeout> { server.client().send(anyRequest) }
    }

    @Test
    fun transportFailureIsUnreachable() = runTest {
        for (error in listOf(UnknownHostException(), ConnectException(), java.io.IOException())) {
            val server = StubServer(StubServer.Reply.Failure(error))
            assertThrows<NetworkError.Unreachable> { server.client().send(anyRequest) }
        }
    }

    @Test
    fun notFoundIsHttpErrorWithMessage() = runTest {
        val server = StubServer(StubServer.json(404, Fixtures.error404))
        val error = assertThrows<HttpError> {
            server.client().send(anyRequest, serializer<Envelope<UserContentResponse>>())
        }
        assertEquals(HttpError(404, "content not found"), error)
    }

    @Test
    fun serverErrorWithoutJSONIsHttpError() = runTest {
        val server = StubServer(StubServer.json(500, "<html>Bad Gateway</html>"))
        val error = assertThrows<HttpError> { server.client().send(anyRequest) }
        assertEquals(HttpError(500, null), error)
        assertEquals("The server returned an error (500).", error.message)
    }

    @Test
    fun badJSONIsNetworkError() = runTest {
        val server = StubServer(StubServer.json(200, "{\"data\": "))
        assertThrows<NetworkError.UndecodableBody> {
            server.client().send(anyRequest, serializer<Envelope<UserContentResponse>>())
        }
    }

    /** Android only: over a real connection, which `URLSession` handles itself on iOS. */
    @Test
    fun aSilentServerTimesOutAndACancelledCallerCancelsTheCall() = runTest {
        MockWebServer().use { server ->
            server.start()
            repeat(2) { server.enqueue(MockResponse.Builder().headersDelay(30, TimeUnit.SECONDS).build()) }
            val config = ServerConfig(InMemoryPreferences())
            config.setURL(server.url("/").toString())
            val okHttp = OkHttpClient()
            val client = HTTPClient(config, okHttp)

            assertThrows<NetworkError.Timeout> { client.send(anyRequest.copy(timeout = 100.milliseconds)) }

            val sending = launch { client.send(anyRequest) }
            eventually { okHttp.dispatcher.runningCallsCount() == 1 }
            sending.cancelAndJoin()
            eventually { okHttp.dispatcher.runningCallsCount() == 0 }
        }
    }
}

class ServerConfigTests {
    private val preferences = InMemoryPreferences()

    @Test
    fun defaultsToCairn() = runTest {
        assertEquals("https://cairnreader.app", ServerConfig(preferences).url())
    }

    @Test
    fun normalizes() {
        val cases = mapOf(
            "https://cairn.example.com" to "https://cairn.example.com",
            "  cairn.example.com//  " to "https://cairn.example.com",
            "http://localhost:8080/" to "http://localhost:8080",
            "HTTPS://Cairn.example.com" to "HTTPS://Cairn.example.com",
            "https:/cairn.example.com" to "https://cairn.example.com",
            "https://" to "https://cairnreader.app",
            "not a host" to "https://cairnreader.app",
            "" to "https://cairnreader.app",
        )
        for ((input, expected) in cases) assertEquals(expected, ServerConfig.normalize(input))
    }

    @Test
    fun savingReportsChangesAndPersists() = runTest {
        val server = ServerConfig(preferences)
        assertTrue(server.setURL("cairn.example.com"))
        assertEquals("https://cairn.example.com", ServerConfig(preferences).url())
        assertFalse(server.setURL("https://cairn.example.com/"))

        assertTrue(server.setURL(""))
        assertEquals(ServerConfig.DEFAULT_URL, server.url())
        assertNull(preferences.data.value[ServerConfig.KEY])
        assertFalse(server.setURL(ServerConfig.DEFAULT_URL))
    }

    @Test
    fun recognisesServersOnTheLocalNetwork() {
        val cases = mapOf(
            "https://10.0.0.5" to true,
            "https://172.16.0.1" to true,
            "https://172.31.255.1:8443" to true,
            "https://192.168.1.20/cairn" to true,
            "https://169.254.1.1" to true,
            "https://[fe80::1]" to true,
            "https://[fd12:3456::1]:8443" to true,
            "https://[::ffff:192.168.1.2]" to true,
            "https://cairn.local" to true,
            "https://Cairn.LOCAL." to true,
            "https://nas" to true,
            "https://nas:8443" to true,
            ServerConfig.DEFAULT_URL to false,
            "https://selfhost.example.com" to false,
            "https://10.example.com" to false,
            "https://local.example.com" to false,
            "https://notlocal.com" to false,
            "https://8.8.8.8" to false,
            "https://172.15.0.1" to false,
            "https://172.32.0.1" to false,
            "https://192.169.0.1" to false,
            "https://[2606:4700::1111]" to false,
            // The device itself, which needs no permission.
            "http://localhost:8080" to false,
            "http://127.0.0.1" to false,
            "http://[::1]" to false,
            "not a url" to false,
        )
        assertEquals(cases, cases.mapValues { (url, _) -> ServerConfig.isLocalNetwork(url) })
    }
}
