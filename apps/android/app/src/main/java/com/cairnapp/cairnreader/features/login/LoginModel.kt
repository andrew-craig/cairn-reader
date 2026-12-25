package com.cairnapp.cairnreader.features.login

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cairnapp.cairnreader.models.HttpError
import com.cairnapp.cairnreader.models.User
import com.cairnapp.cairnreader.services.AuthService
import com.cairnapp.cairnreader.services.ServerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The Login form's state and actions. Signing in goes through [AuthService], then [onSignedIn] tells
 * the `SessionModel`.
 */
class LoginModel(
    private val auth: AuthService,
    private val server: ServerConfig,
    private val onSignedIn: suspend () -> Unit,
) : ViewModel() {
    var email by mutableStateOf("")
    val passwordState = TextFieldState()
    var password by passwordState
    var serverURL by mutableStateOf("")
    var isWorking by mutableStateOf(false)
        private set

    /** The last failure, shown under the form; cleared by the next action. */
    var errorMessage by mutableStateOf<String?>(null)
        private set

    /** The server in use; null until it is read from the preferences. */
    var savedServerURL by mutableStateOf<String?>(null)
        private set

    val isDefaultServer: Boolean get() = savedServerURL == ServerConfig.DEFAULT_URL

    init {
        viewModelScope.launch { readServer() }
    }

    /**
     * Signs in with this device's id. The backend answers 401 for a device it has not seen, and only
     * then is the device registered: any other failure is not a reason to create an account.
     */
    suspend fun continueWithDevice() = perform {
        try {
            auth.loginWithDevice()
        } catch (e: HttpError) {
            if (e.status != 401) throw e
            auth.registerWithDevice()
        }
    }

    /**
     * [onAccepted] runs once the server has accepted the email and password and before the fields are
     * cleared, so a password manager can offer to save them.
     */
    suspend fun signIn(onAccepted: () -> Unit = {}) {
        val (email, password) = credentials() ?: return
        perform(onAccepted) { auth.loginWithEmail(email, password) }
    }

    /** As [signIn], for a new account. */
    suspend fun createAccount(onAccepted: () -> Unit = {}) {
        val (email, password) = credentials() ?: return
        perform(onAccepted) { auth.registerWithEmail(email, password) }
    }

    /**
     * Saves the server URL. Tokens belong to the server that issued them, so [AuthService] clears the
     * session when the server changes. An empty field means the default server.
     */
    suspend fun saveServer() {
        errorMessage = null
        auth.setServerURL(serverURL)
        readServer()
    }

    /** Goes back to the default server (clearing the session if that changes the server). */
    suspend fun resetServer() {
        serverURL = ""
        saveServer()
    }

    private suspend fun readServer() {
        val url = server.url()
        serverURL = url
        savedServerURL = url
    }

    private fun credentials(): Pair<String, String>? {
        val email = email.trim()
        if (email.isEmpty() || password.isEmpty()) {
            errorMessage = "Please enter both email and password"
            return null
        }
        return email to password
    }

    private suspend fun perform(onAccepted: () -> Unit = {}, signIn: suspend () -> User) {
        if (isWorking) return
        isWorking = true
        errorMessage = null
        try {
            try {
                val _ = signIn()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMessage = e.message ?: e.toString()
                return
            }
            onAccepted()
            email = ""
            password = ""
            onSignedIn()
        } finally {
            isWorking = false
        }
    }
}
