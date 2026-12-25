package com.cairnapp.cairnreader.features.login

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.services.AuthService
import com.cairnapp.cairnreader.services.ServerConfig
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.InMemoryPreferences
import com.cairnapp.cairnreader.support.InMemorySessionStorage
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.jsonBody
import com.cairnapp.cairnreader.support.jsonObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class LoginScreenTests {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val server = StubServer(StubServer.json(401, AuthFixtures.errorBody("Invalid credentials")))
    private val config = ServerConfig(InMemoryPreferences())

    /** The permissions the screen asked for; every request is refused. */
    private val requested = mutableListOf<Any?>()
    private val refusing = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
            ) {
                requested += input
                val _ = dispatchResult(requestCode, false)
            }
        }
    }

    private fun show() {
        val auth = AuthService(server.client(config), InMemorySessionStorage(), deviceID = { "device-1" })
        val model = LoginModel(auth, config) {}
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides refusing) {
                CairnTheme { LoginScreen(model) }
            }
        }
    }

    private fun field(label: String) = compose.onNode(hasText(label) and hasSetTextAction())

    private fun isObfuscated(value: Boolean) =
        SemanticsMatcher.expectValue(SemanticsProperties.IsPasswordObfuscated, value)

    private fun saveServer(url: String) {
        show()
        compose.onNodeWithText("Powered by", substring = true).performClick()
        field("Server").performTextReplacement(url)
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil { compose.onAllNodes(hasText("Save")).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun theFieldsAreSetUpForPasswordManagersAndTheKeyboardSignsIn() {
        show()
        field("Email").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentType))
            .performTextInput("me@example.com")
        field("Password")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.Password))
            .performTextInput("secret")

        field("Password").performImeAction()

        compose.waitUntil { compose.onAllNodes(hasText("Invalid credentials")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(
            jsonObject("""{ "email": "me@example.com", "password": "secret" }"""), server.requests[0].jsonBody,
        )
    }

    @Test
    fun thePasswordCanBeShown() {
        show()
        field("Password").performTextInput("secret")
        field("Password").assert(isObfuscated(true))

        compose.onNodeWithContentDescription("Show password").performClick()

        field("Password").assert(isObfuscated(false))
        compose.onNodeWithContentDescription("Hide password").assertIsDisplayed()
    }

    @Test
    fun aLocalServerAsksForLocalNetworkAccessAndIsSavedEvenIfRefused() {
        saveServer("https://192.168.1.20")

        assertEquals("https://192.168.1.20", runBlocking { config.url() })
        assertEquals(listOf<Any?>(Manifest.permission.ACCESS_LOCAL_NETWORK), requested)
        compose.onNodeWithText("Server saved, but", substring = true).assertIsDisplayed()
    }

    @Test
    fun aPublicServerNeverAsksForLocalNetworkAccess() {
        saveServer("https://selfhost.example.com")

        assertEquals("https://selfhost.example.com", runBlocking { config.url() })
        assertEquals(emptyList<Any?>(), requested)
    }

    /** Before Android 17 local addresses need no permission. */
    @Test
    @Config(sdk = [36])
    fun olderAndroidVersionsAreNotAsked() {
        saveServer("https://192.168.1.20")

        assertEquals("https://192.168.1.20", runBlocking { config.url() })
        assertEquals(emptyList<Any?>(), requested)
    }
}
