package com.cairnapp.cairnreader.app

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnapp.cairnreader.models.NetworkError
import com.cairnapp.cairnreader.models.User
import com.cairnapp.cairnreader.services.AuthService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Whether someone is signed in, for the UI. Mirrors [AuthService], including sign-outs the service
 * makes itself (a rejected refresh during a background request, a server change), and owns the
 * signed-in user's [UserSession].
 *
 * Lives as long as the app ([scope]), not a screen.
 */
class SessionModel(
    val auth: AuthService,
    scope: CoroutineScope,
    private val makeSession: (User, AuthService) -> UserSession,
) {
    /** True until [start] has checked the saved session. */
    var isLoading by mutableStateOf(true)
        private set

    /** The signed-in user's session; null when signed out. */
    var session by mutableStateOf<UserSession?>(null)
        private set

    /**
     * The signed-in user as last read from [AuthService]; can be newer than `session.user` (an
     * upgraded device account has an email).
     */
    var user by mutableStateOf<User?>(null)
        private set

    val isAuthenticated: Boolean get() = session != null

    /** One change of session at a time, so a sign-in waits until the last user's data is erased. */
    private val changing = Mutex()

    init {
        scope.launch {
            // Re-read rather than assume null: a sign-in may already have followed.
            auth.signOuts.collect { setUser { auth.user() } }
        }
    }

    /**
     * Restores the saved session at launch, refreshing the token if it is about to expire. When the
     * server cannot be reached the saved session is kept: offline is not signed out.
     */
    suspend fun start() {
        val user = try {
            auth.validatedUser()
        } catch (e: CancellationException) {
            throw e
        } catch (_: NetworkError) {
            auth.user()
        } catch (e: Exception) {
            Log.e("auth", "Checking the saved session failed", e)
            null
        }
        setUser { user }
        isLoading = false
    }

    /**
     * Picks up the session after signing in through [AuthService], or the user's new details after
     * an account change (upgrading a device account).
     */
    suspend fun login() = setUser { auth.user() }

    /**
     * Signs out and deletes the user's on-device data. Runs to the end even if the caller is
     * cancelled, as the screen that asked goes away with the session.
     */
    suspend fun logout() = withContext(NonCancellable) {
        auth.logout()
        setUser { auth.user() }
    }

    /**
     * Records the user, and replaces the session when the signed-in user changed, closing the old
     * one (which erases its data) after the UI has stopped showing it.
     */
    private suspend fun setUser(read: suspend () -> User?) = withContext(NonCancellable + Dispatchers.Main.immediate) {
        changing.withLock {
            val newUser = read()
            user = newUser
            val old = session
            if (newUser?.id == old?.user?.id) return@withLock
            session = null
            old?.close()
            session = newUser?.let { makeSession(it, auth) }
        }
    }
}
