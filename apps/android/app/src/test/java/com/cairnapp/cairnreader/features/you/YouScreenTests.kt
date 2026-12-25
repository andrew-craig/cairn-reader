package com.cairnapp.cairnreader.features.you

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.app.SessionModel
import com.cairnapp.cairnreader.features.main.Route
import com.cairnapp.cairnreader.services.ReadService
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.Fixtures
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.date
import com.cairnapp.cairnreader.support.makeAuth
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class YouScreenTests {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = MainScope()
    private val server = StubServer {
        if (it.url.encodedPath.endsWith("/count")) {
            StubServer.json(200, """{ "data": { "count": 1234 } }""")
        } else {
            StubServer.json(200, Fixtures.subscriptions)
        }
    }
    private var now = date(1_700_000_000)
    private val auth = makeAuth(server)
    private val model = YouModel(ReadService(auth, AuthFixtures.user.id)) { now }
    private val routes = mutableListOf<Route>()

    @After
    fun tearDown() = scope.cancel()

    private fun show() {
        val sessionModel = SessionModel(auth, scope) { _, _ -> error("Not signed in here") }
        compose.setContent { CairnTheme { YouScreen(model, sessionModel, onNavigate = { routes += it }) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("1,234").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun showsTheCountsAndOpensTheScreens() {
        show()
        compose.onNodeWithText("Anonymous user").assertIsDisplayed()
        // One node, so TalkBack reads the count with its title.
        compose.onNodeWithText("Bookmarks").assertTextContains("1,234").performClick()
        compose.onNodeWithText("Account").performClick()

        assertEquals(listOf(Route.Bookmarks, Route.Account), routes)
    }

    @Test
    fun refetchesStaleCountsWhenTheAppReturns() {
        show()
        assertTrue(model.isVisible)
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertFalse(model.isVisible)
        now += YouModel.REFETCH_INTERVAL + 1.seconds

        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

        compose.waitUntil(5_000) {
            compose.waitForIdle()
            server.requests.size == 4
        }
        assertTrue(model.isVisible)
    }
}
