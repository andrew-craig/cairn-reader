package com.cairnapp.cairnreader.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.features.main.MainTabsModel
import com.cairnapp.cairnreader.services.StoredSession
import com.cairnapp.cairnreader.store.Outbox
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.InMemorySessionStorage
import com.cairnapp.cairnreader.support.MainDispatcherRule
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.inMemoryDatabase
import com.cairnapp.cairnreader.support.makeAuth
import com.cairnapp.cairnreader.support.temporaryCache
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The sync cases of the iOS file are in [SyncTriggerTests]. */
@RunWith(AndroidJUnit4::class)
class RootViewTests {
    @get:Rule
    val main = MainDispatcherRule()

    private fun TestScope.model(session: StoredSession?) =
        SessionModel(makeAuth(StubServer(), InMemorySessionStorage(session)), backgroundScope) { user, auth ->
            UserSession(user, auth, isOnline = { true }, inMemoryDatabase(), temporaryCache())
        }

    @Test
    fun rootFollowsTheSession() = runTest {
        val model = model(AuthFixtures.valid)
        assertEquals(RootScreen.Loading, RootScreen(model))

        model.start()
        assertEquals(AuthFixtures.user, (RootScreen(model) as RootScreen.SignedIn).session.user)

        model.logout()
        assertEquals(RootScreen.SignedOut, RootScreen(model))
    }

    @Test
    fun rootIsSignedOutWithoutASavedSession() = runTest {
        val model = model(null)
        model.start()
        assertEquals(RootScreen.SignedOut, RootScreen(model))
    }

    @Test
    fun rejectionWording() {
        assertEquals(
            "Failed to archive article", MainTabsModel.message(Outbox.Rejection("a", Outbox.Field.STATUS)),
        )
        assertEquals("Failed to save to Reads", MainTabsModel.message(Outbox.Rejection("a", Outbox.Field.LIST)))
    }
}
