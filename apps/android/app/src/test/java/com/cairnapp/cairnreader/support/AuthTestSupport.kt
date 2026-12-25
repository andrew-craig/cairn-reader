package com.cairnapp.cairnreader.support

import com.cairnapp.cairnreader.models.User
import com.cairnapp.cairnreader.services.AuthService
import com.cairnapp.cairnreader.services.SessionStorage
import com.cairnapp.cairnreader.services.StoredSession
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class InMemorySessionStorage(session: StoredSession? = null) : SessionStorage {
    @Volatile
    var session = session
        private set

    override fun load() = session
    override fun save(session: StoredSession) {
        this.session = session
    }

    override fun clear() {
        session = null
    }
}

class SleepRecorder {
    val delays = CopyOnWriteArrayList<Duration>()
}

/** An `AuthService` against [server] that never waits. */
fun makeAuth(
    server: StubServer, storage: SessionStorage = InMemorySessionStorage(AuthFixtures.valid),
    deviceID: String? = "device-1", sleeper: SleepRecorder = SleepRecorder(),
) = AuthService(server.client(), storage, deviceID = { deviceID }, sleep = { sleeper.delays += it })

object AuthFixtures {
    val user = User(
        id = "user-1", emailVerified = false, createdAt = Instant.parse("2020-01-01T00:00:00Z"),
        updatedAt = Instant.parse("2020-01-01T00:00:00Z"),
    )

    /** A saved session comfortably inside its validity window. */
    val valid = StoredSession("access-1", "refresh-1", expiresAt = Clock.System.now() + 1.hours, user)

    /** A saved session whose access token is already past the refresh leeway. */
    val expired = StoredSession("access-1", "refresh-1", expiresAt = Clock.System.now() - 1.seconds, user)

    fun authBody(access: String = "access-2", refresh: String = "refresh-2", email: String? = null) =
        """
        {
          "data": {
            "user": {
              "id": "user-1", ${email?.let { "\"email\": \"$it\"," } ?: ""} "email_verified": false,
              "created_at": "2020-01-01T00:00:00Z", "updated_at": "2020-01-01T00:00:00Z"
            },
            "access_token": "$access", "refresh_token": "$refresh", "expires_in": 3600
          }
        }
        """

    /** A `{ data: user }` body for `user-1`, as the upgrade endpoint answers. */
    fun userBody(email: String) =
        """
        {
          "data": {
            "id": "user-1", "email": "$email", "email_verified": false,
            "created_at": "2020-01-01T00:00:00Z", "updated_at": "2020-01-01T00:00:00Z"
          }
        }
        """

    fun errorBody(message: String) = """{ "error": "error", "message": "$message" }"""
}
