package com.cairnapp.cairnreader.features.account

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.features.account.AccountModel.Alert
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.MainDispatcherRule
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.eventually
import com.cairnapp.cairnreader.support.jsonBody
import com.cairnapp.cairnreader.support.jsonObject
import com.cairnapp.cairnreader.support.makeAuth
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountModelTests {
    @get:Rule
    val main = MainDispatcherRule()

    private class Harness(val server: StubServer) {
        var changes = 0
        val model = AccountModel(makeAuth(server)) { changes += 1 }
    }

    // region Save account

    @Test
    fun saveValidation() = runTest {
        val cases = listOf(
            Triple("", "password1", "Please enter an email address"),
            Triple("   ", "password1", "Please enter an email address"),
            Triple("me@example.com", "", "Please enter a password"),
            Triple("me@example.com", "        ", "Please enter a password"),
            Triple("me@example.com", "short", "Password must be at least 8 characters"),
        )
        for ((email, password, message) in cases) {
            val h = Harness(StubServer())
            h.model.email = email
            h.model.password = password
            h.model.saveAccount()
            assertEquals(Alert.Error(message), h.model.alert)
            assertTrue(h.server.requests.isEmpty())
        }
    }

    @Test
    fun saveUpgradesTheAccount() = runTest {
        val h = Harness(StubServer(StubServer.json(200, AuthFixtures.userBody("me@example.com"))))
        h.model.email = " me@example.com "
        h.model.password = "password1"
        var savedPassword: String? = null

        h.model.saveAccount(onAccepted = { savedPassword = h.model.password })

        assertEquals(listOf("/api/v1/user/user-1/upgrade"), h.server.paths)
        assertEquals("POST", h.server.requests[0].method)
        assertEquals(
            jsonObject("""{ "email": "me@example.com", "password": "password1" }"""), h.server.requests[0].jsonBody,
        )
        assertEquals(Alert.Success("Your account has been saved"), h.model.alert)
        assertEquals(1, h.changes)
        assertEquals("password1", savedPassword)
        assertTrue(h.model.email.isEmpty() && h.model.password.isEmpty())
        assertFalse(h.model.isWorking)
    }

    @Test
    fun saveFailureShowsTheServerMessageAndKeepsFields() = runTest {
        val h = Harness(StubServer(StubServer.json(409, AuthFixtures.errorBody("email already registered"))))
        h.model.email = "me@example.com"
        h.model.password = "password1"

        h.model.saveAccount()

        assertEquals(Alert.Error("email already registered"), h.model.alert)
        assertEquals(0, h.changes)
        assertEquals("me@example.com", h.model.email)
        assertEquals("password1", h.model.password)
    }

    @Test
    fun saveWhileOfflineSaysTheServerIsUnreachable() = runTest {
        val h = Harness(StubServer(StubServer.offline))
        h.model.email = "me@example.com"
        h.model.password = "password1"
        h.model.saveAccount()
        assertEquals(Alert.Error("Unable to reach the server. Please try again later."), h.model.alert)
    }

    /** The server may have made the change already, so the session must still pick it up. */
    @Test
    fun leavingTheScreenDoesNotAbandonASave() = runTest {
        val answer = CountDownLatch(1)
        val h = Harness(
            StubServer {
                answer.await()
                StubServer.json(200, AuthFixtures.userBody("me@example.com"))
            },
        )
        h.model.email = "me@example.com"
        h.model.password = "password1"
        val saving = launch { h.model.saveAccount() }
        eventually { h.server.requests.isNotEmpty() }

        saving.cancel()
        answer.countDown()
        saving.join()

        assertEquals(1, h.changes)
    }

    // endregion
    // region Change password

    @Test
    fun changePasswordValidation() = runTest {
        val cases = listOf(
            listOf("", "newpassword", "newpassword", "Please enter your current password"),
            listOf("  ", "newpassword", "newpassword", "Please enter your current password"),
            listOf("oldpassword", "", "", "Please enter a new password"),
            listOf("oldpassword", "short", "short", "New password must be at least 8 characters"),
            listOf("oldpassword", "newpassword", "newpassword2", "Passwords do not match"),
        )
        for ((current, new, confirm, message) in cases) {
            val h = Harness(StubServer())
            h.model.currentPassword = current
            h.model.newPassword = new
            h.model.confirmPassword = confirm
            h.model.changePassword()
            assertEquals(Alert.Error(message), h.model.alert)
            assertTrue(h.server.requests.isEmpty())
        }
    }

    @Test
    fun changePasswordSendsBothPasswords() = runTest {
        val h = Harness(StubServer(StubServer.json(200, "{}")))
        h.model.currentPassword = "oldpassword"
        h.model.newPassword = "newpassword"
        h.model.confirmPassword = "newpassword"

        h.model.changePassword()

        assertEquals(listOf("/api/v1/user/user-1/password"), h.server.paths)
        assertEquals("PUT", h.server.requests[0].method)
        assertEquals(
            jsonObject("""{ "current_password": "oldpassword", "new_password": "newpassword" }"""),
            h.server.requests[0].jsonBody,
        )
        assertEquals(Alert.Success("Your password has been changed"), h.model.alert)
        assertEquals("", h.model.currentPassword + h.model.newPassword + h.model.confirmPassword)
        assertEquals(0, h.changes)
    }

    @Test
    fun changePasswordFailureShowsTheServerMessageAndKeepsFields() = runTest {
        val h = Harness(StubServer(StubServer.json(400, AuthFixtures.errorBody("password too weak"))))
        h.model.currentPassword = "oldpassword"
        h.model.newPassword = "newpassword"
        h.model.confirmPassword = "newpassword"

        h.model.changePassword()

        assertEquals(Alert.Error("password too weak"), h.model.alert)
        assertEquals("newpassword", h.model.newPassword)
    }

    // endregion
}
