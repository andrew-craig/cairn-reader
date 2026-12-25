package com.cairnapp.cairnreader.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.services.AuthError
import com.cairnapp.cairnreader.services.AuthService
import com.cairnapp.cairnreader.services.HTTPRequest
import com.cairnapp.cairnreader.services.StoredSession
import com.cairnapp.cairnreader.store.AppDatabase
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.InMemorySessionStorage
import com.cairnapp.cairnreader.support.MainDispatcherRule
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.StubServer.Companion.json
import com.cairnapp.cairnreader.support.StubServer.Companion.offline
import com.cairnapp.cairnreader.support.assertThrows
import com.cairnapp.cairnreader.support.context
import com.cairnapp.cairnreader.support.eventually
import com.cairnapp.cairnreader.support.makeAuth
import com.cairnapp.cairnreader.support.storedArticle
import com.cairnapp.cairnreader.support.temporaryCache
import com.cairnapp.cairnreader.support.temporaryFile
import java.io.File
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionModelTests {
    @get:Rule
    val main = MainDispatcherRule()

    /** The database file of the session made last, so a test can check that it is erased. */
    private lateinit var file: File

    private fun TestScope.makeModel(auth: AuthService) = SessionModel(auth, backgroundScope) { user, sessionAuth ->
        file = temporaryFile("store.sqlite")
        UserSession(user, sessionAuth, isOnline = { true }, AppDatabase(context, file), temporaryCache())
    }

    private fun TestScope.makeModel(server: StubServer, session: StoredSession?) =
        makeModel(makeAuth(server, InMemorySessionStorage(session)))

    @Test
    fun startRestoresValidSession() = runTest {
        val model = makeModel(StubServer(), AuthFixtures.valid)
        assertTrue(model.isLoading)

        model.start()

        assertFalse(model.isLoading)
        assertEquals(AuthFixtures.user, model.user)
        assertTrue(model.isAuthenticated)
    }

    @Test
    fun startWithoutSessionIsSignedOut() = runTest {
        val model = makeModel(StubServer(), session = null)
        model.start()
        assertFalse(model.isLoading)
        assertFalse(model.isAuthenticated)
    }

    /** Offline at launch with an expiring token: stay signed in with the saved session. */
    @Test
    fun startKeepsSessionWhenRefreshIsUnreachable() = runTest {
        val model = makeModel(StubServer(offline), AuthFixtures.expired)
        model.start()
        assertEquals(AuthFixtures.user, model.user)
        assertTrue(model.isAuthenticated)
    }

    @Test
    fun startSignsOutWhenRefreshIsRejected() = runTest {
        val server = StubServer(json(401, AuthFixtures.errorBody("invalid refresh token")))
        val model = makeModel(server, AuthFixtures.expired)
        model.start()
        assertNull(model.user)
    }

    @Test
    fun loginPicksUpTheNewSession() = runTest {
        val model = makeModel(StubServer(json(200, AuthFixtures.authBody(email = "a@b.com"))), session = null)
        model.start()

        model.auth.loginWithEmail("a@b.com", "pw")
        model.login()

        assertEquals("a@b.com", model.user?.email)
    }

    /**
     * After a device account is upgraded, `login()` shows its email and keeps the session (and its
     * data): the user id is unchanged.
     */
    @Test
    fun loginPicksUpAnUpgradedAccountInTheSameSession() = runTest {
        val model = makeModel(StubServer(json(200, AuthFixtures.userBody(email = "a@b.com"))), AuthFixtures.valid)
        model.start()
        val session = model.session!!

        model.auth.upgradeAccount("a@b.com", "password1")
        model.login()

        assertEquals("a@b.com", model.user?.email)
        assertSame(session, model.session)
    }

    @Test
    fun startCreatesASessionForTheRestoredUser() = runTest {
        val model = makeModel(StubServer(), AuthFixtures.valid)
        model.start()
        assertEquals(AuthFixtures.user, model.session?.user)
    }

    @Test
    fun logoutClosesTheSessionAndErasesItsDatabase() = runTest {
        val model = makeModel(StubServer(json(200, "{}")), AuthFixtures.valid)
        model.start()
        model.session!!.articles.upsertMany(listOf(storedArticle("a1")))
        assertTrue(file.exists())

        model.logout()

        assertNull(model.session)
        assertFalse(file.exists())
    }

    /** A refresh rejected during a background request signs the UI out too and erases the data. */
    @Test
    fun followsSignOutByTheService() = runTest {
        val server = StubServer(json(401, "{}"), json(401, AuthFixtures.errorBody("invalid refresh token")))
        val model = makeModel(server, AuthFixtures.valid)
        model.start()
        model.session!!.articles.upsertMany(listOf(storedArticle("a1")))

        assertThrows<AuthError.SessionExpired> {
            model.auth.authorizedRequest(HTTPRequest(HTTPRequest.Method.GET, "/x"))
        }

        eventually { !model.isAuthenticated && !file.exists() }
    }
}
