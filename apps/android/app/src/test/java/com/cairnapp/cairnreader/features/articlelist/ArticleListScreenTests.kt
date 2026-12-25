package com.cairnapp.cairnreader.features.articlelist

import androidx.activity.ComponentActivity
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.app.SessionModel
import com.cairnapp.cairnreader.features.main.MainNavigation
import com.cairnapp.cairnreader.features.main.MainTab
import com.cairnapp.cairnreader.features.main.MainTabs
import com.cairnapp.cairnreader.features.main.Route
import com.cairnapp.cairnreader.features.main.rememberMainNavigation
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.services.Connectivity
import com.cairnapp.cairnreader.services.SystemService
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.SyncFixtures
import com.cairnapp.cairnreader.support.SyncHarness
import com.cairnapp.cairnreader.support.context
import com.cairnapp.cairnreader.support.jsonBody
import com.cairnapp.cairnreader.support.jsonObject
import com.cairnapp.cairnreader.support.makeAuth
import com.cairnapp.cairnreader.support.query
import com.cairnapp.cairnreader.support.storedArticle
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Generous, for a loaded machine; a condition that holds ends the wait at once. */
private const val TIMEOUT = 30_000L

/** Reads, Feed and Bookmarks as `MainTabs` shows them: what their models' tests cannot tell. */
@RunWith(AndroidJUnit4::class)
class ArticleListScreenTests {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Volatile private var online = true

    /** Page requests wait until it is counted down. */
    @Volatile private var held = CountDownLatch(0)

    @Volatile private var reads = SyncFixtures.readsPage(listOf("r1", "r2"))
    @Volatile private var feed = SyncFixtures.readsPage(listOf("f1", "f2"), list = ContentList.FEED)

    private val server = StubServer { request ->
        val id = request.url.pathSegments.last()
        when {
            !online -> StubServer.offline
            request.method == "PATCH" -> SyncFixtures.ok
            id == "search" -> StubServer.json(200, SyncFixtures.readsPage(listOf("found")))
            id != "user-1" -> StubServer.json(200, SyncFixtures.detail(id))
            request.query["cursor"] != null ->
                StubServer.json(200, SyncFixtures.readsPage(listOf("last"), skip = 20))
            else -> {
                held.await()
                StubServer.json(200, if (request.query["list"] == "feed") feed else reads)
            }
        }
    }
    private val harness = SyncHarness(server)
    private val scope = MainScope()
    private lateinit var navigation: MainNavigation

    @After
    fun tearDown() {
        held.countDown()
        scope.cancel()
    }

    private fun showTabs() = compose.setContent {
        CairnTheme {
            navigation = rememberMainNavigation()
            MainTabs(
                harness.session, SessionModel(makeAuth(server), scope) { _, _ -> harness.session },
                Connectivity(context), SystemService(server.client()), navigation,
            )
        }
    }

    private fun waitFor(text: String, shown: Boolean = true) = compose.waitUntil(TIMEOUT) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() == shown
    }

    private fun select(tab: String) = compose.onNode(hasText(tab) and isSelectable()).performClick()

    private fun pressBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun performAction(row: String, label: String) {
        val actions = compose.onNodeWithText(row).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnUiThread { actions.single { it.label == label }.action() }
    }

    private fun listRequests(list: String) = server.requests.count {
        it.url.pathSegments.last() == "user-1" && it.query["list"] == list
    }

    @Test
    fun swipingAReadToTheStartArchivesIt() {
        showTabs()
        waitFor("r1")

        compose.onNodeWithText("r1").performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.onNodeWithText("r1").assertIsDisplayed()

        compose.onNodeWithText("r1").performTouchInput { swipeLeft() }
        waitFor("r1", shown = false)
        compose.onNodeWithText("r2").assertIsDisplayed()
        compose.waitUntil(TIMEOUT) { "PATCH r1" in harness.requests }
    }

    @Test
    fun swipingAFeedItemToTheEndSavesItToReads() {
        showTabs()
        select("Feed")
        waitFor("f1")

        compose.onNodeWithText("f1").performTouchInput { swipeRight() }

        waitFor("f1", shown = false)
        compose.waitUntil(TIMEOUT) { "PATCH f1" in harness.requests }
        assertEquals(jsonObject("""{ "list": "reads" }"""), server.requests.single { it.method == "PATCH" }.jsonBody)
    }

    @Test
    fun theSwipesAreAccessibilityActions() {
        showTabs()
        waitFor("r1")
        performAction("r1", "Archive")
        waitFor("r1", shown = false)

        select("Feed")
        waitFor("f1")
        performAction("f1", "Save to Reads")
        waitFor("f1", shown = false)
    }

    @Test
    fun aRowTheModelKeepsSpringsBack() {
        var performed = 0
        compose.setContent {
            CairnTheme {
                val action = ArticleRowAction(
                    "Archive", R.drawable.ic_archive, CairnTheme.colors.success,
                    SwipeToDismissBoxValue.EndToStart,
                ) { performed++ }
                SwipeableRow(storedArticle("kept"), action) { ArticleRow(storedArticle("kept"), onClick = {}) }
            }
        }

        compose.onNodeWithText("kept").performTouchInput { swipeLeft() }
        compose.mainClock.advanceTimeBy(3_000)

        assertEquals(1, performed)
        compose.onNodeWithText("kept").assertLeftPositionInRootIsEqualTo(0.dp)
    }

    @Test
    fun searchReplacesTheListUntilBackClosesIt() {
        showTabs()
        waitFor("r1")

        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("term")
        waitFor("found")
        compose.onNodeWithText("r1").assertDoesNotExist()

        // Another tab and back: still the results.
        select("Feed")
        waitFor("f1")
        select("Reads")
        compose.onNodeWithText("found").assertIsDisplayed()

        pressBack()
        waitFor("r1")
        compose.onNodeWithText("found").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun backClosesTheSearchOfAPushedScreenBeforeTheScreen() {
        showTabs()
        select("You")
        compose.runOnUiThread { navigation.navigate(navigation.top, Route.Bookmarks) }
        waitFor("r1")
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("term")
        waitFor("found")

        pressBack()
        waitFor("r1")
        assertEquals(Route.Bookmarks, navigation.top)

        pressBack()
        assertEquals(Route.Root(MainTab.YOU), navigation.top)
    }

    @Test
    fun retryLoadsTheListAfterAFailure() {
        online = false
        showTabs()
        waitFor("Couldn’t load your reading list")

        online = true
        compose.onNodeWithText("Retry").performClick()

        waitFor("r1")
    }

    @Test
    fun aListOnScreenRefreshesWhenPulledDown() {
        showTabs()
        waitFor("r1")
        reads = SyncFixtures.readsPage(listOf("r0", "r1"))

        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown() }

        waitFor("r0")
        // At the top, where a new row belongs.
        compose.onNodeWithText("r0").assertIsDisplayed()
    }

    @Test
    fun theLastRowLoadsTheNextPageAndTheListKeepsItsPlace() {
        reads = SyncFixtures.readsPage((0..<20).map { "p$it" }, hasMore = true, cursor = "c1")
        showTabs()
        waitFor("p0")
        assertEquals(1, listRequests("reads"))

        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(19)
        compose.waitUntil(TIMEOUT) { listRequests("reads") == 2 }
        compose.onNodeWithText("p19").performClick()
        assertTrue(navigation.top is Route.Article)
        waitFor("p18", shown = false)

        pressBack()

        compose.onNodeWithText("p19").assertIsDisplayed()
    }

    /** The sync goes on without the screen, and is not a failure. */
    @Test
    fun leavingTheTabMidSyncIsNotAFailure() {
        held = CountDownLatch(1)
        showTabs()
        compose.waitUntil(TIMEOUT) { listRequests("reads") == 1 }

        select("You")
        held.countDown()
        select("Reads")

        waitFor("r1")
        compose.onNodeWithText("Showing cached data — pull to refresh").assertDoesNotExist()
    }

    @Test
    fun appearingRefreshesFeedOncePerIntervalAndBookmarksEveryTime() {
        showTabs()
        select("Feed")
        waitFor("f1")
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertEquals(1, listRequests("feed"))

        val bookmarkRequests = { server.requests.count { it.query["is_favorite"] == "true" && "limit" in it.query } }
        select("You")
        compose.runOnUiThread { navigation.navigate(navigation.top, Route.Bookmarks) }
        waitFor("r1")
        assertEquals(1, bookmarkRequests())
        compose.onNodeWithText("r1").performClick()
        waitFor("r2", shown = false)
        pressBack()
        compose.waitUntil(TIMEOUT) { bookmarkRequests() == 2 }
    }
}
