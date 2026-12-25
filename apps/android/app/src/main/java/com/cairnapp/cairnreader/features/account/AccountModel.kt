package com.cairnapp.cairnreader.features.account

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.cairnapp.cairnreader.features.login.getValue
import com.cairnapp.cairnreader.features.login.setValue
import com.cairnapp.cairnreader.services.AuthService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * The Account form: saving a device account with an email and password, or changing an email account's
 * password.
 *
 * [onAccountChanged] runs after a successful upgrade, so the session picks up the email.
 */
class AccountModel(private val auth: AuthService, private val onAccountChanged: suspend () -> Unit) : ViewModel() {
    /** An outcome: an error is shown in the form, a success in a snackbar. */
    sealed interface Alert {
        val message: String

        data class Error(override val message: String) : Alert
        data class Success(override val message: String) : Alert
    }

    // Save account (device accounts).
    var email by mutableStateOf("")
    val passwordState = TextFieldState()
    var password by passwordState

    // Change password (email accounts).
    val currentPasswordState = TextFieldState()
    var currentPassword by currentPasswordState
    val newPasswordState = TextFieldState()
    var newPassword by newPasswordState
    val confirmPasswordState = TextFieldState()
    var confirmPassword by confirmPasswordState

    var isWorking by mutableStateOf(false)
        private set

    /** The last outcome; cleared by the next action, or once a success has been shown. */
    var alert by mutableStateOf<Alert?>(null)

    /**
     * [onAccepted] runs once the server has accepted the password and before the fields are cleared, so a
     * password manager can offer to save it.
     */
    suspend fun saveAccount(onAccepted: () -> Unit = {}) {
        val email = email.trim()
        val password = password
        validateSave(email, password)?.let {
            alert = Alert.Error(it)
            return
        }
        perform({ auth.upgradeAccount(email, password) }) {
            onAccepted()
            onAccountChanged()
            this.email = ""
            this.password = ""
            "Your account has been saved"
        }
    }

    /** As [saveAccount], for the new password. */
    suspend fun changePassword(onAccepted: () -> Unit = {}) {
        val current = currentPassword
        val new = newPassword
        validateChange(current, new, confirmPassword)?.let {
            alert = Alert.Error(it)
            return
        }
        perform({ auth.changePassword(current, new) }) {
            onAccepted()
            currentPassword = ""
            newPassword = ""
            confirmPassword = ""
            "Your password has been changed"
        }
    }

    /**
     * Runs [request] once at a time; on success runs [success] and shows its message, on failure shows
     * the error's message and keeps the fields. Runs to the end even if the user leaves the screen: the
     * server may already have made the change.
     */
    private suspend fun perform(request: suspend () -> Unit, success: suspend () -> String) {
        if (isWorking) return
        isWorking = true
        alert = null
        withContext(NonCancellable) {
            alert = try {
                request()
                Alert.Success(success())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Alert.Error(e.message ?: e.toString())
            } finally {
                isWorking = false
            }
        }
    }

    companion object {
        const val MINIMUM_PASSWORD_LENGTH = 8

        private fun validateSave(email: String, password: String): String? = when {
            email.isEmpty() -> "Please enter an email address"
            password.isBlank() -> "Please enter a password"
            password.length < MINIMUM_PASSWORD_LENGTH -> "Password must be at least 8 characters"
            else -> null
        }

        private fun validateChange(current: String, new: String, confirm: String): String? = when {
            current.isBlank() -> "Please enter your current password"
            new.isBlank() -> "Please enter a new password"
            new.length < MINIMUM_PASSWORD_LENGTH -> "New password must be at least 8 characters"
            new != confirm -> "Passwords do not match"
            else -> null
        }
    }
}
