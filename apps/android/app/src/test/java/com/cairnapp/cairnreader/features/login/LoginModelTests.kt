package com.cairnapp.cairnreader.features.login

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.services.AuthService
import com.cairnapp.cairnreader.services.ServerConfig
import com.cairnapp.cairnreader.services.StoredSession
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.InMemoryPreferences
import com.cairnapp.cairnreader.support.InMemorySessionStorage
import com.cairnapp.cairnreader.support.MainDispatcherRule
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.jsonBody
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LoginModelTests {
    @get:Rule
    val main = MainDispatcherRule()

    private class Harness(val server: StubServer, session: StoredSession? = null) {
        val config = ServerConfig(InMemoryPreferences())
        val storage = InMemorySessionStorage(session)
        var signedIn = 0
        val model = LoginModel(
            AuthService(server.client(config), storage, deviceID = { "device-1" }, sleep = {}), config,
        ) { signedIn += 1 }
    }

    private val authOK = StubServer.json(200, AuthFixtures.authBody())
    private val unauthorized = StubServer.json(401, AuthFixtures.errorBody("device not found"))

    @Test
    fun deviceLoginSignsIn() = runTest {
        val h = Harness(StubServer(authOK))
        h.model.continueWithDevice()
        assertEquals(listOf("/api/v1/auth/login/mobile"), h.server.paths)
        assertEquals(1, h.signedIn)
        assertNull(h.model.errorMessage)
        assertFalse(h.model.isWorking)
    }

    @Test
    fun deviceLoginFallsBackToRegisterOn401() = runTest {
        val h = Harness(StubServer(unauthorized, authOK))
        h.model.continueWithDevice()
        assertEquals(listOf("/api/v1/auth/login/mobile", "/api/v1/auth/register/mobile"), h.server.paths)
        assertEquals(1, h.signedIn)
    }

    @Test
    fun deviceLoginDoesNotRegisterOtherFailures() = runTest {
        val replies = listOf(
            StubServer.json(500, AuthFixtures.errorBody("boom")),
            StubServer.json(429, AuthFixtures.errorBody("slow down")),
            StubServer.offline,
        )
        for (reply in replies) {
            val h = Harness(StubServer(reply, authOK))
            h.model.continueWithDevice()
            assertEquals(listOf("/api/v1/auth/login/mobile"), h.server.paths)
            assertEquals(0, h.signedIn)
            assertNotNull(h.model.errorMessage)
        }
    }

    @Test
    fun registerFailureAfterFallbackIsShown() = runTest {
        val h = Harness(StubServer(unauthorized, StubServer.json(409, AuthFixtures.errorBody("conflict"))))
        h.model.continueWithDevice()
        assertEquals("conflict", h.model.errorMessage)
        assertEquals(0, h.signedIn)
    }

    @Test
    fun emailSignInSendsTrimmedEmail() = runTest {
        val h = Harness(StubServer(authOK))
        h.model.email = "  me@example.com "
        h.model.password = "secret"
        var savedPassword: String? = null
        h.model.signIn(onAccepted = { savedPassword = h.model.password })
        assertEquals(listOf("/api/v1/auth/login"), h.server.paths)
        assertEquals(JsonPrimitive("me@example.com"), h.server.requests[0].jsonBody["email"])
        assertEquals(1, h.signedIn)
        // A password manager still finds the password when it is told to save it...
        assertEquals("secret", savedPassword)
        // ...and the next person to see the form does not.
        assertTrue(h.model.email.isEmpty() && h.model.password.isEmpty())
    }

    @Test
    fun createAccountRegisters() = runTest {
        val h = Harness(StubServer(authOK))
        h.model.email = "me@example.com"
        h.model.password = "secret"
        h.model.createAccount()
        assertEquals(listOf("/api/v1/auth/register"), h.server.paths)
        assertEquals(1, h.signedIn)
    }

    @Test
    fun emailActionsNeedBothFields() = runTest {
        val h = Harness(StubServer())
        h.model.email = "me@example.com"
        h.model.signIn()
        assertEquals("Please enter both email and password", h.model.errorMessage)
        h.model.email = ""
        h.model.password = "secret"
        h.model.createAccount()
        assertEquals("Please enter both email and password", h.model.errorMessage)
        assertTrue(h.server.requests.isEmpty())
    }

    @Test
    fun rejectedLoginShowsServerMessageAndKeepsFields() = runTest {
        val h = Harness(StubServer(StubServer.json(401, AuthFixtures.errorBody("Invalid credentials"))))
        h.model.email = "me@example.com"
        h.model.password = "wrong"
        var accepted = false
        h.model.signIn(onAccepted = { accepted = true })
        assertEquals("Invalid credentials", h.model.errorMessage)
        assertEquals("wrong", h.model.password)
        assertEquals(0, h.signedIn)
        assertFalse(accepted)
    }

    @Test
    fun nextActionClearsTheError() = runTest {
        val h = Harness(StubServer(StubServer.json(500, AuthFixtures.errorBody("boom")), authOK))
        h.model.continueWithDevice()
        assertEquals("boom", h.model.errorMessage)
        h.model.continueWithDevice()
        assertNull(h.model.errorMessage)
    }

    @Test
    fun serverChangeClearsTheSession() = runTest {
        val h = Harness(StubServer(), AuthFixtures.valid)
        h.model.serverURL = "selfhost.example.com/"
        h.model.saveServer()
        assertEquals("https://selfhost.example.com", h.config.url())
        assertEquals("https://selfhost.example.com", h.model.serverURL)
        assertNull(h.storage.session)
    }

    @Test
    fun unchangedServerKeepsTheSession() = runTest {
        val h = Harness(StubServer(), AuthFixtures.valid)
        h.model.saveServer()
        assertNotNull(h.storage.session)
    }

    @Test
    fun emptyServerFieldMeansTheDefault() = runTest {
        val h = Harness(StubServer())
        h.model.serverURL = "https://selfhost.example.com"
        h.model.saveServer()
        h.model.serverURL = ""
        h.model.saveServer()
        assertEquals(ServerConfig.DEFAULT_URL, h.config.url())
        assertEquals(ServerConfig.DEFAULT_URL, h.model.serverURL)
    }

    @Test
    fun resetServerRestoresTheDefaultAndClearsTheSession() = runTest {
        val h = Harness(StubServer(), AuthFixtures.valid)
        h.model.serverURL = "https://selfhost.example.com"
        h.model.saveServer()
        h.storage.save(AuthFixtures.valid)
        assertFalse(h.model.isDefaultServer)
        h.model.resetServer()
        assertEquals(ServerConfig.DEFAULT_URL, h.config.url())
        assertEquals(ServerConfig.DEFAULT_URL, h.model.serverURL)
        assertTrue(h.model.isDefaultServer)
        assertNull(h.storage.session)
    }

    @Test
    fun startsWithTheSavedServer() = runTest {
        val config = ServerConfig(InMemoryPreferences())
        val _ = config.setURL("https://selfhost.example.com")
        val auth = AuthService(StubServer().client(config), InMemorySessionStorage(), deviceID = { "device-1" })
        val model = LoginModel(auth, config) {}
        assertEquals("https://selfhost.example.com", model.serverURL)
        assertFalse(model.isDefaultServer)
    }
}
