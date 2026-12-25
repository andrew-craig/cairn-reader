package com.cairnapp.cairnreader.services

import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.AuthResponse
import com.cairnapp.cairnreader.models.HttpError
import com.cairnapp.cairnreader.models.NetworkError
import com.cairnapp.cairnreader.models.User
import com.cairnapp.cairnreader.services.HTTPRequest.Method
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.InMemorySessionStorage
import com.cairnapp.cairnreader.support.SleepRecorder
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.StubServer.Companion.json
import com.cairnapp.cairnreader.support.StubServer.Companion.offline
import com.cairnapp.cairnreader.support.assertThrows
import com.cairnapp.cairnreader.support.bearer
import com.cairnapp.cairnreader.support.context
import com.cairnapp.cairnreader.support.jsonBody
import com.cairnapp.cairnreader.support.jsonObject
import com.cairnapp.cairnreader.support.makeAuth
import com.cairnapp.cairnreader.support.temporaryFile
import java.net.SocketTimeoutException
import java.security.KeyStoreException
import java.util.concurrent.CountDownLatch
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private val anyRequest = HTTPRequest(Method.GET, "/api/v1/x")
private const val REFRESH = "/api/v1/auth/refresh"

/** Refresh outcomes, driven through a request with an expired token. */
@RunWith(AndroidJUnit4::class)
class AuthRefreshTests {
    private val storage = InMemorySessionStorage(AuthFixtures.expired)

    @Test
    fun unreachableKeepsSessionAndThrowsNetworkError() = runTest {
        for (reply in listOf(offline, StubServer.Reply.Failure(SocketTimeoutException()))) {
            val auth = makeAuth(StubServer(reply), storage)

            assertThrows<NetworkError> { auth.authorizedRequest(anyRequest) }

            assertEquals(AuthFixtures.expired, storage.session)
            assertNotNull(auth.user())
        }
    }

    @Test
    fun unreadableSuccessBodyKeepsSession() = runTest {
        val bodies = listOf("<html>Please log in to the WiFi</html>", """{ "data": { "access_token": "a" } }""")
        for (body in bodies) {
            val auth = makeAuth(StubServer(json(200, body)), storage)

            assertThrows<NetworkError.UndecodableBody> { auth.authorizedRequest(anyRequest) }

            assertEquals(AuthFixtures.expired, storage.session)
        }
    }

    @Test
    fun rejectionClearsSession() = runTest {
        for (status in listOf(401, 403)) {
            val storage = InMemorySessionStorage(AuthFixtures.expired)
            val server = StubServer(json(status, AuthFixtures.errorBody("invalid refresh token")))
            val auth = makeAuth(server, storage)

            assertThrows<AuthError.SessionExpired> { auth.authorizedRequest(anyRequest) }

            assertNull(storage.session)
            assertNull(auth.user())
            assertEquals(listOf(REFRESH), server.paths)
        }
    }

    /** Rate limits and server errors are not a verdict on the refresh token. */
    @Test
    fun otherStatusesKeepSession() = runTest {
        for (status in listOf(400, 404, 429, 500, 503)) {
            val auth = makeAuth(StubServer(json(status, AuthFixtures.errorBody("nope"))), storage)

            assertThrows<NetworkError> { auth.authorizedRequest(anyRequest) }

            assertEquals(AuthFixtures.expired, storage.session)
        }
    }

    @Test
    fun successStoresRotatedPairAndSendsRequestWithIt() = runTest {
        val server = StubServer(json(200, AuthFixtures.authBody()), json(200, "{}"))

        makeAuth(server, storage).authorizedRequest(anyRequest)

        assertEquals(jsonObject("""{"refresh_token":"refresh-1"}"""), server.requests[0].jsonBody)
        assertEquals("Bearer access-2", server.requests[1].bearer)
        val session = storage.session!!
        assertEquals("access-2", session.accessToken)
        assertEquals("refresh-2", session.refreshToken)
        assertTrue(session.expiresAt - Clock.System.now() > 3500.seconds)
    }

    @Test
    fun validTokenIsNotRefreshed() = runTest {
        val server = StubServer(json(200, "{}"))
        makeAuth(server).authorizedRequest(anyRequest)
        assertEquals(listOf("/api/v1/x"), server.paths)
    }

    @Test
    fun concurrentRequestsWithExpiredTokenShareOneRefresh() = runTest {
        val server = StubServer { request ->
            json(200, if (request.url.encodedPath == REFRESH) AuthFixtures.authBody() else "{}")
        }
        val auth = makeAuth(server, storage)

        List(5) { launch(Dispatchers.Default) { auth.authorizedRequest(anyRequest) } }.forEach { it.join() }

        assertEquals(1, server.paths.count { it == REFRESH })
        val sent = server.requests.filter { it.url.encodedPath == "/api/v1/x" }
        assertEquals(List(5) { "Bearer access-2" }, sent.map { it.bearer })
    }

    /** Android only: a coroutine's cancellation reaches what it calls, unlike a Swift task's awaited task. */
    @Test
    fun aCancelledRequestDoesNotCancelTheRefreshOthersWaitFor() = runTest {
        val refreshing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = StubServer { request ->
            if (request.url.encodedPath == REFRESH) {
                refreshing.countDown()
                release.await()
                json(200, AuthFixtures.authBody())
            } else {
                json(200, "{}")
            }
        }
        val auth = makeAuth(server, storage)

        val first = launch(Dispatchers.Default) { auth.authorizedRequest(anyRequest) }
        refreshing.await()
        val second = launch(start = CoroutineStart.UNDISPATCHED) { auth.authorizedRequest(anyRequest) }
        first.cancelAndJoin()
        release.countDown()
        second.join()

        assertFalse(second.isCancelled)
        assertEquals(listOf(REFRESH, "/api/v1/x"), server.paths)
        assertEquals("access-2", storage.session?.accessToken)
    }
}

@RunWith(AndroidJUnit4::class)
class AuthorizedRequestTests {
    private val storage = InMemorySessionStorage(AuthFixtures.valid)

    @Test
    fun noSessionThrowsWithoutARequest() = runTest {
        val server = StubServer()
        val auth = makeAuth(server, InMemorySessionStorage())

        assertThrows<AuthError.SessionExpired> { auth.authorizedRequest(anyRequest) }
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun attachesBearerOverCallerAuthorizationAndKeepsOtherHeaders() = runTest {
        val server = StubServer(json(200, "{}"))
        val headers = mapOf("X-Trace" to "abc", "Authorization" to "Bearer attacker")

        makeAuth(server).authorizedRequest(anyRequest.copy(headers = headers))

        assertEquals("Bearer access-1", server.requests[0].bearer)
        assertEquals("abc", server.requests[0].header("X-Trace"))
    }

    @Test
    fun decodesTheResponse() = runTest {
        val server = StubServer(json(200, AuthFixtures.authBody()))
        val response = makeAuth(server).authorizedRequest(anyRequest, serializer<Envelope<AuthResponse>>())
        assertEquals("access-2", response.data.accessToken)
    }

    @Test
    fun unauthorizedRefreshesOnceAndRetriesWithRotatedToken() = runTest {
        val server = StubServer(json(401, "{}"), json(200, AuthFixtures.authBody()), json(200, "{}"))

        makeAuth(server).authorizedRequest(anyRequest)

        assertEquals(listOf("/api/v1/x", REFRESH, "/api/v1/x"), server.paths)
        assertEquals("Bearer access-2", server.requests[2].bearer)
    }

    @Test
    fun unauthorizedThenRejectedRefreshClearsSession() = runTest {
        val server = StubServer(json(401, "{}"), json(401, AuthFixtures.errorBody("invalid refresh token")))
        assertThrows<AuthError.SessionExpired> { makeAuth(server, storage).authorizedRequest(anyRequest) }
        assertNull(storage.session)
    }

    @Test
    fun unauthorizedThenUnreachableRefreshKeepsSession() = runTest {
        val server = StubServer(json(401, "{}"), offline)
        assertThrows<NetworkError.Unreachable> { makeAuth(server, storage).authorizedRequest(anyRequest) }
        assertEquals(AuthFixtures.valid, storage.session)
    }

    /** A rotated token that is rejected too is a dead session, not an ordinary 401. */
    @Test
    fun secondUnauthorizedAfterRefreshClearsSession() = runTest {
        val server = StubServer(json(401, "{}"), json(200, AuthFixtures.authBody()), json(401, "{}"))
        assertThrows<AuthError.SessionExpired> { makeAuth(server, storage).authorizedRequest(anyRequest) }
        assertNull(storage.session)
    }

    @Test
    fun retryDroppingAfterRefreshKeepsRotatedSession() = runTest {
        val server = StubServer(json(401, "{}"), json(200, AuthFixtures.authBody()), offline)
        assertThrows<NetworkError.Unreachable> { makeAuth(server, storage).authorizedRequest(anyRequest) }
        assertEquals("access-2", storage.session?.accessToken)
    }

    @Test
    fun unreachableWithValidTokenIsNetworkError() = runTest {
        assertThrows<NetworkError.Unreachable> { makeAuth(StubServer(offline)).authorizedRequest(anyRequest) }
    }

    @Test
    fun otherStatusIsHttpErrorAndKeepsSession() = runTest {
        val auth = makeAuth(StubServer(json(404, AuthFixtures.errorBody("not found"))), storage)

        val error = assertThrows<HttpError> { auth.authorizedRequest(anyRequest) }

        assertEquals(HttpError(404, "not found"), error)
        assertEquals(AuthFixtures.valid, storage.session)
    }

    @Test
    fun concurrentUnauthorizedResponsesShareOneRefresh() = runTest {
        val server = StubServer { request ->
            when {
                request.url.encodedPath == REFRESH -> json(200, AuthFixtures.authBody())
                request.bearer == "Bearer access-1" -> json(401, "{}")
                else -> json(200, "{}")
            }
        }
        val auth = makeAuth(server)

        List(5) { launch(Dispatchers.Default) { auth.authorizedRequest(anyRequest) } }.forEach { it.join() }

        assertEquals(1, server.paths.count { it == REFRESH })
    }
}

@RunWith(AndroidJUnit4::class)
class AuthRetryTests {
    private val sleeper = SleepRecorder()
    private val response = serializer<Envelope<AuthResponse>>()

    @Test
    fun clientErrorIsNotRetried() = runTest {
        val server = StubServer(json(400, AuthFixtures.errorBody("bad")))

        val error = assertThrows<HttpError> {
            makeAuth(server, sleeper = sleeper).authorizedRequestWithRetry(anyRequest, response)
        }

        assertEquals(HttpError(400, "bad"), error)
        assertEquals(1, server.requests.size)
        assertTrue(sleeper.delays.isEmpty())
    }

    @Test
    fun serverErrorIsRetriedThreeTimesWithBackoff() = runTest {
        val server = StubServer { json(500, "{}") }

        val error = assertThrows<HttpError> {
            makeAuth(server, sleeper = sleeper).authorizedRequestWithRetry(anyRequest, response)
        }

        assertEquals(HttpError(500, null), error)
        assertEquals(4, server.requests.size)
        assertEquals(listOf(1.seconds, 2.seconds, 4.seconds), sleeper.delays)
    }

    @Test
    fun networkErrorIsRetriedUntilSuccess() = runTest {
        val server = StubServer(offline, json(200, AuthFixtures.authBody()))

        val answer = makeAuth(server).authorizedRequestWithRetry(anyRequest, response)

        assertEquals("user-1", answer.data.user.id)
        assertEquals(2, server.requests.size)
    }

    @Test
    fun expiredSessionIsNotRetried() = runTest {
        val auth = makeAuth(StubServer(), InMemorySessionStorage(), sleeper = sleeper)
        assertThrows<AuthError.SessionExpired> { auth.authorizedRequestWithRetry(anyRequest, response) }
        assertTrue(sleeper.delays.isEmpty())
    }
}

@RunWith(AndroidJUnit4::class)
class AuthLoginTests {
    private val entryPoints: Map<String, suspend (AuthService) -> User> = mapOf(
        "/api/v1/auth/login" to { it.loginWithEmail("a@b.com", "pw") },
        "/api/v1/auth/register" to { it.registerWithEmail("a@b.com", "pw") },
        "/api/v1/auth/login/mobile" to { it.loginWithDevice() },
        "/api/v1/auth/register/mobile" to { it.registerWithDevice() },
    )

    @Test
    fun successStoresSession() = runTest {
        for ((path, call) in entryPoints) {
            val storage = InMemorySessionStorage()
            val server = StubServer(json(200, AuthFixtures.authBody()))

            val user = call(makeAuth(server, storage))

            assertEquals("user-1", user.id)
            assertEquals(listOf(path), server.paths)
            assertEquals("access-2", storage.session?.accessToken)
            assertEquals(user, storage.session?.user)
        }
    }

    @Test
    fun emailLoginSendsCredentials() = runTest {
        val server = StubServer(json(200, AuthFixtures.authBody()))
        makeAuth(server).loginWithEmail("a@b.com", "pw")
        assertEquals(jsonObject("""{"email":"a@b.com","password":"pw"}"""), server.requests[0].jsonBody)
    }

    /** Callers tell a rejected credential (4xx) from a broken server (5xx) by status, not text. */
    @Test
    fun failureIsHttpErrorWithStatusAndMessage() = runTest {
        for (status in listOf(401, 500)) {
            for (call in entryPoints.values) {
                val server = StubServer(json(status, AuthFixtures.errorBody("server says no")))
                val error = assertThrows<HttpError> { call(makeAuth(server)) }
                assertEquals(HttpError(status, "server says no"), error)
            }
        }
    }

    /** A captive portal answering 200 with a login page did not reach the API. */
    @Test
    fun captivePortalIsNetworkError() = runTest {
        for (call in entryPoints.values) {
            val server = StubServer(json(200, "<html>Please log in to the WiFi</html>"))
            assertThrows<NetworkError.UndecodableBody> { call(makeAuth(server)) }
        }
    }

    @Test
    fun unreachableIsNetworkError() = runTest {
        for (call in entryPoints.values) {
            assertThrows<NetworkError.Unreachable> { call(makeAuth(StubServer(offline))) }
        }
    }

    /**
     * The user service matches device accounts by exact string, and the React Native app sent
     * `ANDROID_ID` as it is. Uses the real provider.
     */
    @Test
    fun deviceLoginSendsAndroidIDUnmodified() = runTest {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "9774d56d682e549c")
        val server = StubServer(json(200, AuthFixtures.authBody()))
        val auth = AuthService(
            server.client(), InMemorySessionStorage(), deviceID = { AuthService.androidID(context) },
        )

        auth.loginWithDevice()

        assertEquals(jsonObject("""{"expo_device_id":"9774d56d682e549c"}"""), server.requests[0].jsonBody)
    }

    @Test
    fun missingDeviceIDThrowsWithoutARequest() = runTest {
        val server = StubServer()
        assertThrows<AuthError.DeviceIDUnavailable> { makeAuth(server, deviceID = null).loginWithDevice() }
        assertTrue(server.requests.isEmpty())
    }
}

@RunWith(AndroidJUnit4::class)
class AuthSessionTests {
    private val storage = InMemorySessionStorage(AuthFixtures.valid)

    @Test
    fun logoutRevokesRefreshTokenAndClears() = runTest {
        val server = StubServer(json(200, "{}"))
        val auth = makeAuth(server, storage)

        auth.logout()

        assertEquals(listOf("/api/v1/auth/logout"), server.paths)
        assertEquals("Bearer access-1", server.requests[0].bearer)
        assertEquals(jsonObject("""{"refresh_token":"refresh-1"}"""), server.requests[0].jsonBody)
        assertNull(storage.session)
        assertNull(auth.user())
    }

    @Test
    fun logoutClearsWhenServerIsUnreachable() = runTest {
        makeAuth(StubServer(offline), storage).logout()
        assertNull(storage.session)
    }

    @Test
    fun logoutSignalsSignOut() = runTest {
        val auth = makeAuth(StubServer(json(200, "{}")))
        auth.logout()
        auth.signOuts.first()
    }

    @Test
    fun restoresSavedSession() = runTest {
        val server = StubServer(json(200, "{}"))
        val auth = makeAuth(server, storage)

        assertEquals(AuthFixtures.user, auth.user())
        auth.authorizedRequest(anyRequest)
        assertEquals("Bearer access-1", server.requests[0].bearer)
    }

    @Test
    fun validatedUserRefreshesAnExpiredToken() = runTest {
        val server = StubServer(json(200, AuthFixtures.authBody()))
        val auth = makeAuth(server, InMemorySessionStorage(AuthFixtures.expired))

        assertEquals("user-1", auth.validatedUser()?.id)
        assertEquals(listOf(REFRESH), server.paths)
    }

    @Test
    fun validatedUserIsNilWhenRefreshIsRejected() = runTest {
        val server = StubServer(json(401, AuthFixtures.errorBody("invalid refresh token")))
        assertNull(makeAuth(server, InMemorySessionStorage(AuthFixtures.expired)).validatedUser())
    }

    @Test
    fun validatedUserThrowsWhenRefreshIsUnreachable() = runTest {
        val auth = makeAuth(StubServer(offline), InMemorySessionStorage(AuthFixtures.expired))
        assertThrows<NetworkError.Unreachable> { auth.validatedUser() }
    }

    @Test
    fun changingServerClearsSession() = runTest {
        val auth = makeAuth(StubServer(), storage)

        assertFalse(auth.setServerURL(ServerConfig.DEFAULT_URL))
        assertEquals(AuthFixtures.valid, storage.session)

        assertTrue(auth.setServerURL("cairn.example.com"))
        assertNull(storage.session)
        assertNull(auth.user())
    }

    @Test
    fun changePasswordAcceptsEmptyNoContent() = runTest {
        val server = StubServer(json(204, ""))

        makeAuth(server).changePassword(current = "old", new = "new")

        assertEquals("PUT", server.requests[0].method)
        assertEquals(listOf("/api/v1/user/user-1/password"), server.paths)
        assertEquals(
            jsonObject("""{"current_password":"old","new_password":"new"}"""), server.requests[0].jsonBody,
        )
    }

    @Test
    fun changePasswordReportsServerMessage() = runTest {
        val server = StubServer(json(400, AuthFixtures.errorBody("wrong password")))
        val error = assertThrows<HttpError> { makeAuth(server).changePassword(current = "old", new = "new") }
        assertEquals(HttpError(400, "wrong password"), error)
    }

    @Test
    fun changePasswordUnreachableIsNetworkError() = runTest {
        assertThrows<NetworkError.Unreachable> {
            makeAuth(StubServer(offline)).changePassword(current = "old", new = "new")
        }
    }

    @Test
    fun upgradeAccountSavesUpgradedUser() = runTest {
        val server = StubServer(json(200, AuthFixtures.userBody(email = "a@b.com")))

        val user = makeAuth(server, storage).upgradeAccount("a@b.com", "password1")

        assertEquals("a@b.com", user.email)
        assertEquals(listOf("/api/v1/user/user-1/upgrade"), server.paths)
        assertEquals(jsonObject("""{"email":"a@b.com","password":"password1"}"""), server.requests[0].jsonBody)
        assertEquals("a@b.com", storage.session?.user?.email)
        assertEquals("access-1", storage.session?.accessToken)
    }

    @Test
    fun upgradeAccountUnreachableIsNetworkError() = runTest {
        assertThrows<NetworkError.Unreachable> {
            makeAuth(StubServer(offline)).upgradeAccount("a@b.com", "password1")
        }
    }
}

/** Android's counterpart of `KeychainSessionStorageTests`, with a key outside the Keystore, which the JVM lacks. */
@RunWith(AndroidJUnit4::class)
class KeystoreSessionStorageTests {
    /** A replaceable AES key; [isBroken] makes it fail until it is deleted. */
    private class FakeKey : SessionKey {
        var isBroken = false
        private var key: SecretKey? = null

        override fun get(): SecretKey {
            if (isBroken) throw KeyStoreException("broken")
            return key ?: KeyGenerator.getInstance("AES").generateKey().also { key = it }
        }

        override fun delete() {
            key = null
            isBroken = false
        }
    }

    private val file = temporaryFile("session")
    private val key = FakeKey()
    private val storage = KeystoreSessionStorage(file, key)

    @Test
    fun roundTrips() {
        assertNull(storage.load())

        storage.save(AuthFixtures.valid)
        assertEquals(AuthFixtures.valid, storage.load())

        val rotated = AuthFixtures.valid.copy(accessToken = "access-2")
        storage.save(rotated)
        assertEquals(rotated, storage.load())

        storage.clear()
        assertNull(storage.load())
    }

    @Test
    fun theFileHoldsNoPlaintext() {
        storage.save(AuthFixtures.valid)
        assertFalse(file.readText(Charsets.ISO_8859_1).contains("refresh-1"))
    }

    @Test
    fun anUnreadableFileMeansSignedOut() {
        for (content in listOf("", "short", "long enough to hold an initialization vector and a tag")) {
            file.writeText(content)
            assertNull(storage.load())
        }
    }

    @Test
    fun aLostKeyMeansSignedOutAndTheNextSaveWorks() {
        storage.save(AuthFixtures.valid)
        key.delete()
        assertNull(storage.load())

        key.isBroken = true
        assertNull(storage.load())
        storage.save(AuthFixtures.valid)
        assertEquals(AuthFixtures.valid, storage.load())
    }
}
