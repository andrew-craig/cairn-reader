package com.cairnapp.cairnreader.services

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import android.util.Log
import com.cairnapp.cairnreader.models.AuthResponse
import com.cairnapp.cairnreader.models.ChangePasswordRequest
import com.cairnapp.cairnreader.models.DeviceCredentials
import com.cairnapp.cairnreader.models.EmailCredentials
import com.cairnapp.cairnreader.models.HttpError
import com.cairnapp.cairnreader.models.NetworkError
import com.cairnapp.cairnreader.models.RefreshTokenRequest
import com.cairnapp.cairnreader.models.User
import com.cairnapp.cairnreader.services.HTTPRequest.Method
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.serializer

/**
 * The session is gone (none was saved, or the server rejected it): the user has to sign in. Never
 * thrown for an unreachable server, which is a [NetworkError].
 */
sealed class AuthError(message: String) : Exception(message) {
    class SessionExpired : AuthError("Session expired. Please log in again.")
    class DeviceIDUnavailable : AuthError("Failed to get device ID.")
}

/**
 * Owns the session: signs in and out, keeps the tokens in [SessionStorage], and sends authorized
 * requests, refreshing the access token when it is about to expire or is rejected.
 *
 * A failed refresh signs the user out only when the server rejected the refresh token (401 or
 * 403). Anything else — no connection, a 429 or 5xx, an unreadable body — keeps the session and
 * surfaces as [NetworkError], so being offline never looks like "please log in again".
 *
 * [deviceID] is the id the backend knows device accounts by ([androidID]).
 */
class AuthService(
    private val client: HTTPClient,
    private val storage: SessionStorage,
    private val deviceID: suspend () -> String?,
    private val sleep: suspend (Duration) -> Unit = { delay(it) },
) {
    /** Runs the refresh, which must outlive the request that started it: others await it too. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Guards the fields below; never held during a request. */
    private val mutex = Mutex()
    private var isLoaded = false
    private var session: StoredSession? = null
    private var refreshTask: Deferred<Unit>? = null

    private val signOutChannel = Channel<Unit>(Channel.UNLIMITED)

    /**
     * Emits whenever the session is cleared, including by the service itself (a rejected refresh, a
     * server change). One consumer: `SessionModel`.
     */
    val signOuts: Flow<Unit> = signOutChannel.receiveAsFlow()

    suspend fun user(): User? = locked { session?.user }

    // region Sign in and out

    suspend fun loginWithEmail(email: String, password: String): User =
        authenticate("/api/v1/auth/login", HTTPClient.encode(EmailCredentials(email, password)))

    suspend fun registerWithEmail(email: String, password: String): User =
        authenticate("/api/v1/auth/register", HTTPClient.encode(EmailCredentials(email, password)))

    suspend fun loginWithDevice(): User =
        authenticate("/api/v1/auth/login/mobile", HTTPClient.encode(DeviceCredentials(deviceIdentifier())))

    suspend fun registerWithDevice(): User =
        authenticate("/api/v1/auth/register/mobile", HTTPClient.encode(DeviceCredentials(deviceIdentifier())))

    /**
     * Revokes the refresh token on the server when it can be reached, and clears the session either
     * way.
     */
    suspend fun logout() {
        locked { session }?.let { session ->
            val request = HTTPRequest(
                Method.POST, "/api/v1/auth/logout", body = HTTPClient.encode(RefreshTokenRequest(session.refreshToken)),
            ).bearer(session.accessToken)
            try {
                client.send(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Logout request failed", e)
            }
        }
        locked { clearSession() }
    }

    /** Adds an email and password to a device account. */
    suspend fun upgradeAccount(email: String, password: String): User {
        val userID = user()?.id ?: throw AuthError.SessionExpired()
        val request = HTTPRequest(
            Method.POST, "/api/v1/user/$userID/upgrade", body = HTTPClient.encode(EmailCredentials(email, password)),
        )
        val user = authorizedRequest(request, serializer<Envelope<User>>()).data
        locked {
            session?.takeIf { it.user.id == user.id }?.let { save(it.copy(user = user)) }
        }
        return user
    }

    suspend fun changePassword(current: String, new: String) {
        val userID = user()?.id ?: throw AuthError.SessionExpired()
        authorizedRequest(
            HTTPRequest(
                Method.PUT, "/api/v1/user/$userID/password",
                body = HTTPClient.encode(ChangePasswordRequest(currentPassword = current, newPassword = new)),
            ),
        )
    }

    /**
     * Saves the server URL (see [ServerConfig.setURL]). Tokens belong to the server that issued
     * them, so a change clears the session.
     */
    suspend fun setServerURL(input: String): Boolean = locked {
        val changed = client.server.setURL(input)
        if (changed) clearSession()
        changed
    }

    // endregion
    // region Authorized requests

    /**
     * The signed-in user once the access token is known to be valid (refreshed if needed), or null
     * when there is no session or the server rejected it. Throws [NetworkError] when the refresh
     * could not reach the server.
     */
    suspend fun validatedUser(): User? = try {
        validAccessToken()
        user()
    } catch (_: AuthError.SessionExpired) {
        null
    }

    /**
     * Sends [request] with the access token. A 401 refreshes the token and retries once; a second
     * 401, or a rejected refresh, clears the session and throws [AuthError.SessionExpired].
     */
    suspend fun <Value> authorizedRequest(request: HTTPRequest, response: DeserializationStrategy<Value>): Value =
        authorized(request) { client.send(it, response) }

    suspend fun authorizedRequest(request: HTTPRequest) = authorized(request) { client.send(it) }

    /**
     * [authorizedRequest], retrying a [NetworkError] or 5xx up to [MAX_RETRIES] times with
     * exponential backoff (1s, 2s, 4s). Other errors, including 4xx, are thrown at once.
     */
    suspend fun <Value> authorizedRequestWithRetry(
        request: HTTPRequest, response: DeserializationStrategy<Value>,
    ): Value {
        var attempt = 0
        while (true) {
            try {
                return authorizedRequest(request, response)
            } catch (e: Exception) {
                if (attempt == MAX_RETRIES || !isRetryable(e)) throw e
            }
            sleep((1 shl attempt).seconds)
            attempt += 1
        }
    }

    // endregion
    // region Private

    /** Runs [block] with the state to itself, the saved session loaded. */
    private suspend fun <Value> locked(block: suspend () -> Value): Value = mutex.withLock {
        if (!isLoaded) {
            session = withContext(Dispatchers.IO) { storage.load() }
            isLoaded = true
        }
        block()
    }

    private suspend fun authenticate(path: String, body: String): User {
        val response = client.send(HTTPRequest(Method.POST, path, body = body), serializer<Envelope<AuthResponse>>())
        locked { store(response.data) }
        return response.data.user
    }

    private suspend fun deviceIdentifier(): String = deviceID() ?: throw AuthError.DeviceIDUnavailable()

    private suspend fun <Value> authorized(request: HTTPRequest, perform: suspend (HTTPRequest) -> Value): Value {
        val token = validAccessToken()
        try {
            return perform(request.bearer(token))
        } catch (e: HttpError) {
            if (e.status != 401) throw e
        }
        // Concurrent requests rejected with the same token share one refresh.
        locked { if (session?.accessToken == token) refresh() else null }?.await()
        val newToken = locked { session?.accessToken } ?: throw AuthError.SessionExpired()
        try {
            return perform(request.bearer(newToken))
        } catch (e: HttpError) {
            if (e.status != 401) throw e
        }
        Log.e(TAG, "Request rejected again after refresh; signing out")
        locked { clearSession() }
        throw AuthError.SessionExpired()
    }

    private suspend fun validAccessToken(): String {
        locked {
            val session = session ?: throw AuthError.SessionExpired()
            if (session.expiresAt - Clock.System.now() > REFRESH_LEEWAY) return@locked null
            refresh()
        }?.await()
        return locked { session?.accessToken } ?: throw AuthError.SessionExpired()
    }

    /**
     * Single flight: callers that arrive while a refresh is running await that one, so the refresh
     * token is never sent twice. Called with the lock held.
     */
    private fun refresh(): Deferred<Unit> = refreshTask ?: scope.async {
        try {
            performRefresh()
        } finally {
            locked { refreshTask = null }
        }
    }.also { refreshTask = it }

    private suspend fun performRefresh() {
        val refreshToken = locked { session?.refreshToken } ?: throw AuthError.SessionExpired()
        val request = HTTPRequest(
            Method.POST, "/api/v1/auth/refresh", body = HTTPClient.encode(RefreshTokenRequest(refreshToken)),
        )
        val response = try {
            client.send(request, serializer<Envelope<AuthResponse>>()).data
        } catch (e: HttpError) {
            if (e.status == 401 || e.status == 403) {
                Log.e(TAG, "Refresh rejected with ${e.status}; signing out")
                locked { if (session?.refreshToken == refreshToken) clearSession() }
                throw AuthError.SessionExpired()
            }
            // 400, 404, 429 (auth endpoints are rate limited), 5xx: not a verdict on the token.
            Log.e(TAG, "Refresh failed with ${e.status}; keeping the session")
            throw NetworkError.Unreachable(e)
        }
        locked {
            // Signed out (or in as someone else) while the refresh was in flight.
            if (session?.refreshToken != refreshToken) throw AuthError.SessionExpired()
            store(response)
        }
    }

    // Called with the lock held.

    private suspend fun store(response: AuthResponse) = save(
        StoredSession(
            accessToken = response.accessToken, refreshToken = response.refreshToken,
            expiresAt = Clock.System.now() + response.expiresIn.seconds, user = response.user,
        ),
    )

    // Not cancellable, so the saved session never lags behind the one in memory.

    private suspend fun save(session: StoredSession) = withContext(NonCancellable + Dispatchers.IO) {
        this@AuthService.session = session
        storage.save(session)
    }

    private suspend fun clearSession() = withContext(NonCancellable + Dispatchers.IO) {
        session = null
        storage.clear()
        signOutChannel.trySend(Unit)
    }

    // endregion

    companion object {
        /** Refresh the access token when it expires within this time. */
        val REFRESH_LEEWAY = 5.minutes

        /** Retries after the first attempt in [authorizedRequestWithRetry]; the delay doubles from 1s. */
        const val MAX_RETRIES = 3

        private const val TAG = "auth"

        /**
         * The device id, sent exactly as the system formats it: the user service matches it as a
         * string, and it is what the React Native app sent.
         */
        @SuppressLint("HardwareIds")
        fun androidID(context: Context): String? =
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)

        fun isRetryable(error: Throwable): Boolean = when (error) {
            is NetworkError -> true
            is HttpError -> error.status >= 500
            else -> false
        }
    }
}

/** The request with `Authorization` set to [token], replacing any the caller set. */
private fun HTTPRequest.bearer(token: String): HTTPRequest =
    copy(headers = headers + ("Authorization" to "Bearer $token"))
