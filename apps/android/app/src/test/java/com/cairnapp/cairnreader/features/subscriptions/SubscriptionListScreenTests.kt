package com.cairnapp.cairnreader.features.subscriptions

import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.features.subscriptions.SubscriptionListModel.Kind
import com.cairnapp.cairnreader.services.Connectivity
import com.cairnapp.cairnreader.support.Fixtures
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.SyncHarness
import com.cairnapp.cairnreader.support.context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SubscriptionListScreenTests {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val harness = SyncHarness(
        StubServer {
            when {
                it.url.encodedPath.endsWith("/address") ->
                    StubServer.json(200, """{ "data": { "email_address": "abc@in.example.com" } }""")
                it.method == "PUT" ->
                    StubServer.json(200, """{ "data": { "type": "rss", "key": "feed-1", "list": "reads" } }""")
                else -> StubServer.json(200, Fixtures.subscriptions)
            }
        },
    )

    private fun show(kind: Kind) {
        compose.setContent {
            CairnTheme { SubscriptionListScreen(harness.session, Connectivity(context), kind, onBack = {}) }
        }
        val title = if (kind == Kind.NEWSLETTERS) "Newsletter" else "Example Blog"
        compose.waitUntil(5_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun writes() = harness.server.requests.filter { it.method != "GET" }.map { it.method }

    private fun waitForWrites(vararg methods: String) = compose.waitUntil(5_000) {
        compose.waitForIdle()
        writes() == methods.toList()
    }

    private fun inDialog(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    @Test
    fun swipingAsksBeforeUnsubscribing() {
        show(Kind.RSS)
        compose.onNodeWithText("Example Blog").performTouchInput { swipeLeft() }
        compose.onNodeWithText("Stop receiving new articles from “Example Blog”?", substring = true)
            .assertIsDisplayed()

        inDialog("Cancel").performClick()

        // The row is back and nothing was sent.
        compose.onNodeWithText("Example Blog").assertIsDisplayed()
        assertEquals(emptyList<String>(), writes())
    }

    @Test
    fun theAccessibilityActionUnsubscribes() {
        show(Kind.RSS)
        val actions = compose.onNodeWithText("Example Blog").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnUiThread { assertTrue(actions.single { it.label == "Unsubscribe" }.action()) }

        compose.onNode(hasText("Unsubscribe") and hasClickAction()).performClick()

        waitForWrites("DELETE")
        compose.onNodeWithText("No RSS feeds yet").assertIsDisplayed()
    }

    @Test
    fun theMenuRoutesTheSource() {
        show(Kind.RSS)
        compose.onNodeWithContentDescription("Example Blog: new items go to Feed").performClick()
        compose.onNode(hasText("Feed") and hasAnyAncestor(isPopup())).assertIsSelected()

        compose.onNodeWithText("Reads").performClick()

        compose.onNodeWithContentDescription("Example Blog: new items go to Reads").assertIsDisplayed()
        waitForWrites("PUT")
    }

    @Test
    fun theNewsletterAddressIsCopied() {
        show(Kind.NEWSLETTERS)
        compose.onNodeWithContentDescription("Add newsletter").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("abc@in.example.com").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithText("Copy address").performClick()
        compose.waitForIdle()

        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        assertEquals("abc@in.example.com", clip?.getItemAt(0)?.text)
        // The system confirms it.
        compose.onNodeWithText("Copied").assertDoesNotExist()
    }
}
