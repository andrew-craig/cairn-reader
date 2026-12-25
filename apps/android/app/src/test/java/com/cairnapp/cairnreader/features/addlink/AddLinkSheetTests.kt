package com.cairnapp.cairnreader.features.addlink

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.services.Connectivity
import com.cairnapp.cairnreader.services.ReadService
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.Fixtures
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.context
import com.cairnapp.cairnreader.support.jsonBody
import com.cairnapp.cairnreader.support.makeAuth
import java.util.concurrent.CountDownLatch
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowToast

@RunWith(AndroidJUnit4::class)
class AddLinkSheetTests {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val answerAdd = CountDownLatch(1)
    private val server = StubServer {
        if (it.url.encodedPath.endsWith("/detect")) {
            StubServer.json(
                200, """{ "data": { "url": "https://example.com/rss", "type": "feed", "title": "Example Blog" } }""",
            )
        } else {
            answerAdd.await()
            StubServer.json(200, Fixtures.addFeed)
        }
    }
    private var isShown by mutableStateOf(true)
    private var added = 0

    private fun show() = compose.setContent {
        CairnTheme {
            if (isShown) {
                AddLinkSheet(
                    ReadService(makeAuth(server), AuthFixtures.user.id), AddLinkModel.Mode.LINK, Connectivity(context),
                    onAdded = { added += 1 }, onDismiss = { isShown = false },
                )
            }
        }
    }

    @Test
    fun subscribesToADetectedFeedAndCannotBeDismissedMeanwhile() {
        show()
        compose.onNodeWithText("Find feed").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("example.com/rss")
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("RSS feed: Example Blog").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Reads").assertIsSelected()
        compose.onNodeWithText("Feed").performScrollTo().performClick()
        compose.onNodeWithText("Add Feed").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Adding…")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(JsonPrimitive("feed"), server.requests.last().jsonBody["list"])

        // Neither the scrim nor the drag handle offers to close it.
        compose.onNodeWithContentDescription("Close sheet").assertDoesNotExist()
        compose.onNodeWithText("Adding…").assertIsDisplayed()

        answerAdd.countDown()
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            !isShown
        }
        assertEquals(1, added)
        assertEquals(
            "Subscribed to Example Blog. New items will appear in Feed.", ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    fun theModelEndsWithTheSheet() {
        show()
        compose.onNode(hasSetTextAction()).performTextInput("draft")
        compose.onNodeWithText("draft").assertIsDisplayed()

        isShown = false
        compose.waitForIdle()
        isShown = true

        compose.onNodeWithText("draft").assertDoesNotExist()
        assertTrue(server.requests.isEmpty())
    }
}
