package com.cairnapp.cairnreader.app

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The real composition root and activity, without a saved session. */
@RunWith(AndroidJUnit4::class)
@Config(application = CairnReaderApp::class)
class MainActivityTests {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun launchesSignedOut() {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Cairn").fetchSemanticsNodes().isNotEmpty()
        }
    }
}
