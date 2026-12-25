package com.cairnapp.cairnreader.features.main

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.app.LocalNetworkAccess
import com.cairnapp.cairnreader.app.RootView
import com.cairnapp.cairnreader.app.SessionModel
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.features.login.LoginModel
import com.cairnapp.cairnreader.services.Connectivity
import com.cairnapp.cairnreader.services.ServerConfig
import com.cairnapp.cairnreader.services.SystemService
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.InMemoryPreferences
import com.cairnapp.cairnreader.support.InMemorySessionStorage
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.context
import com.cairnapp.cairnreader.support.inMemoryDatabase
import com.cairnapp.cairnreader.support.makeAuth
import com.cairnapp.cairnreader.support.storedArticle
import com.cairnapp.cairnreader.support.temporaryCache
import java.net.InetAddress
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** The signed-in shell, from `RootView` down. */
@RunWith(AndroidJUnit4::class)
class MainTabsTests {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = MainScope()
    private val server = StubServer { request ->
        if (request.url.encodedPath.endsWith("/login")) {
            StubServer.json(200, AuthFixtures.authBody())
        } else {
            StubServer.json(404, AuthFixtures.errorBody("not found"))
        }
    }
    private val auth = makeAuth(server, InMemorySessionStorage(AuthFixtures.valid))
    private val sessionModel = SessionModel(auth, scope) { user, sessionAuth ->
        UserSession(user, sessionAuth, isOnline = { true }, inMemoryDatabase(), temporaryCache())
    }
    private val connectivity = Connectivity(context)
    private lateinit var navigation: MainNavigation
    private val restoration = StateRestorationTester(compose)

    @After
    fun tearDown() = scope.cancel()

    private fun signIn() {
        compose.runOnUiThread { runBlocking { sessionModel.start() } }
    }

    /** The tabs of the signed-in session, with [navigation] to push screens the stubs do not. */
    private fun showTabs() {
        signIn()
        restoration.setContent {
            CairnTheme {
                navigation = rememberMainNavigation()
                MainTabs(
                    sessionModel.session!!, sessionModel, connectivity, SystemService(server.client()), navigation,
                )
            }
        }
    }

    private fun showRoot(serverAddress: String) {
        val config = ServerConfig(InMemoryPreferences())
        val access = LocalNetworkAccess(config) { listOf(InetAddress.getByName(serverAddress)) }
        val loginModel = LoginModel(auth, config) {}
        compose.setContent {
            CairnTheme { RootView(sessionModel, connectivity, SystemService(server.client()), access, loginModel) }
        }
    }

    private fun tab(title: String) = compose.onNode(hasText(title) and isSelectable())

    private fun waitUntilTabs(shown: Boolean) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasText("You") and isSelectable()).fetchSemanticsNodes().isNotEmpty() == shown
    }

    private fun pressBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    @Test
    fun opensOnReadsAndSwitchesTabs() {
        showTabs()
        tab("Reads").assertIsSelected()

        tab("You").performClick()

        tab("You").assertIsSelected()
        compose.onNodeWithText("Bookmarks").assertIsDisplayed()
    }

    @Test
    fun backPopsAScreenThenReturnsToReadsThenLeavesTheApp() {
        showTabs()
        tab("You").performClick()
        compose.onNodeWithText("Account").performScrollTo().performClick()
        compose.onNodeWithText("Bookmarks").assertDoesNotExist()

        pressBack()
        compose.onNodeWithText("Bookmarks").assertIsDisplayed()
        pressBack()
        tab("Reads").assertIsSelected()
        pressBack()
        assertTrue(compose.activity.isFinishing)
    }

    @Test
    fun aTabKeepsItsScreensAndReselectingItReturnsToItsRoot() {
        showTabs()
        tab("You").performClick()
        compose.onNodeWithText("Account").performScrollTo().performClick()
        tab("Feed").performClick()
        tab("You").performClick()
        compose.onNodeWithText("Bookmarks").assertDoesNotExist()

        tab("You").performClick()

        compose.onNodeWithText("Bookmarks").assertIsDisplayed()
    }

    @Test
    fun theReaderHidesTheTabs() {
        showTabs()

        compose.runOnUiThread {
            navigation.navigate(navigation.top, Route.Article(storedArticle("a1").copy(title = "One")))
        }

        compose.onNodeWithContentDescription("Archive").assertIsDisplayed()
        tab("Reads").assertDoesNotExist()
        pressBack()
        tab("Reads").assertIsSelected()
    }

    @Test
    fun theTabAndItsScreensAreRestoredAfterProcessDeath() {
        showTabs()
        val article = Route.Article(storedArticle("a1").copy(title = "One"))
        compose.runOnUiThread { navigation.navigate(navigation.top, article) }
        tab("Reads").assertDoesNotExist()
        compose.runOnUiThread { navigation.select(MainTab.YOU) }
        compose.onNodeWithText("Account").performScrollTo().performClick()

        restoration.emulateSavedInstanceStateRestore()

        assertEquals(Route.Account, navigation.top)
        assertEquals(article, navigation.stack(MainTab.READS).last())
        tab("You").assertIsSelected()
    }

    @Test
    fun aRejectedArchiveIsReported() {
        showTabs()

        // Not `runBlocking`: a screen's coroutine can hold the database and need this thread to let go.
        scope.launch {
            val session = sessionModel.session!!
            session.mutations.archive("a1")
            session.outbox.drain()
        }

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Failed to archive article").fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Android only: the permission can be missing after the user signed in. */
    @Test
    fun aSignedInUserIsAskedForLocalNetworkAccess() {
        signIn()
        showRoot(serverAddress = "192.168.1.20")

        compose.waitUntil(5_000) {
            compose.waitForIdle()
            shadowOf(compose.activity).lastRequestedPermission != null
        }
        assertEquals(
            listOf(Manifest.permission.ACCESS_LOCAL_NETWORK),
            shadowOf(compose.activity).lastRequestedPermission.requestedPermissions.toList(),
        )
    }

    @Test
    fun signingOutEndsNavigation() {
        signIn()
        showRoot(serverAddress = "203.0.113.5")
        tab("You").performClick()
        compose.onAllNodesWithText("Bookmarks").assertCountEquals(1)

        scope.launch { sessionModel.logout() }
        waitUntilTabs(shown = false)

        scope.launch {
            auth.loginWithEmail("a@b.com", "pw")
            sessionModel.login()
        }
        waitUntilTabs(shown = true)
        tab("Reads").assertIsSelected()
    }
}
