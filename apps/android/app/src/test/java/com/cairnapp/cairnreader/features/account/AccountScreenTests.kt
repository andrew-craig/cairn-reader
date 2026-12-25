package com.cairnapp.cairnreader.features.account

import androidx.activity.ComponentActivity
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.app.SessionModel
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.inMemoryDatabase
import com.cairnapp.cairnreader.support.makeAuth
import com.cairnapp.cairnreader.support.temporaryCache
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountScreenTests {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = MainScope()
    private val server = StubServer {
        when (it.url.pathSegments.last()) {
            "upgrade" -> StubServer.json(200, AuthFixtures.userBody("me@example.com"))
            else -> StubServer.json(200, "{}")
        }
    }
    private val sessionModel = SessionModel(makeAuth(server), scope) { user, auth ->
        UserSession(user, auth, isOnline = { true }, inMemoryDatabase(), temporaryCache())
    }

    @After
    fun tearDown() = scope.cancel()

    private fun show() {
        compose.runOnUiThread { runBlocking { sessionModel.start() } }
        compose.setContent { CairnTheme { AccountScreen(sessionModel, onBack = {}) } }
    }

    private fun field(label: String) = compose.onNode(hasText(label) and hasSetTextAction())

    private fun waitForText(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun savingADeviceAccountShowsWhatIsWrongThenSwitchesToChangePassword() {
        show()
        field("Email").performTextInput("me@example.com")
        // So that a password manager suggests one.
        field("Password")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.NewPassword))
            .performTextInput("short")
        field("Password").performImeAction()
        compose.onNodeWithText("Password must be at least 8 characters").assertIsDisplayed()

        field("Password").performTextInput("password1")
        compose.onNodeWithText("Save").performScrollTo().performClick()

        waitForText("Your account has been saved")
        compose.onNodeWithText("me@example.com").assertIsDisplayed()
        field("Current password").assertExists()
    }

    @Test
    fun loggingOutIsConfirmed() {
        show()
        compose.onNodeWithText("Log out").performScrollTo().performClick()
        compose.onNodeWithText("Log out?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(sessionModel.isAuthenticated)

        compose.onNodeWithText("Log out").performClick()
        compose.onNode(hasText("Log out") and hasAnyAncestor(isDialog())).performClick()

        compose.waitUntil(5_000) {
            compose.waitForIdle()
            !sessionModel.isAuthenticated
        }
        assertFalse(sessionModel.isLoading)
    }
}
