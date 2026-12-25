package com.cairnapp.cairnreader.features.reader

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.services.Connectivity
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.Fixtures
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.SyncFixtures
import com.cairnapp.cairnreader.support.SyncHarness
import com.cairnapp.cairnreader.support.context
import com.cairnapp.cairnreader.support.storedArticle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class ReaderScreenTests {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val harness = SyncHarness(
        StubServer { request ->
            val path = request.url.encodedPath
            when {
                path.endsWith("/feedback") && request.method == "GET" -> StubServer.json(404, Fixtures.error404)
                path.endsWith("/feedback") -> StubServer.json(200, Fixtures.feedback)
                request.method == "GET" -> StubServer.json(200, SyncFixtures.detail(request.url.pathSegments.last()))
                else -> StubServer.json(422, AuthFixtures.errorBody("nope"))
            }
        },
    )
    private val connectivity = Connectivity(context)
    private val restoration = StateRestorationTester(compose)
    private var isShown by mutableStateOf(true)
    private var backs = 0

    private fun show(article: Article, next: ((String) -> Article?)? = null) = restoration.setContent {
        CairnTheme {
            if (isShown) ReaderScreen(article, harness.session, connectivity, next, onBack = { backs += 1 })
        }
    }

    private fun webView(): ReaderWebView? {
        fun find(view: View): ReaderWebView? = when (view) {
            is ReaderWebView -> view
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
            else -> null
        }
        return find(compose.activity.window.decorView)
    }

    /** The web view, once it has the page of [id] with its body. */
    private fun waitForPage(id: String = "a1"): ReaderWebView {
        compose.waitUntil(10_000) { webView()?.let { SyncFixtures.body(id) in page(it) } == true }
        return webView()!!
    }

    private fun page(view: WebView): String =
        intercept(view, ReaderWebView.PAGE_URL, isMainFrame = true)!!.data.bufferedReader().readText()

    private fun intercept(view: WebView, url: String, isMainFrame: Boolean = false) =
        shadowOf(view).webViewClient.shouldInterceptRequest(view, Request(url, isMainFrame))

    private fun tapLink(view: WebView, url: String, hasGesture: Boolean = true): Boolean = compose.runOnUiThread {
        shadowOf(view).webViewClient.shouldOverrideUrlLoading(view, Request(url, true, hasGesture))
    }

    private fun waitForText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private class Request(
        private val url: String, private val isMainFrame: Boolean, private val hasGesture: Boolean = false,
    ) : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame() = isMainFrame
        override fun isRedirect() = false
        override fun hasGesture() = hasGesture
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    @Test
    fun thePageHasNoScriptsFilesOrSecondFontScaling() {
        show(storedArticle("a1"))
        val view = waitForPage()

        assertFalse(view.settings.javaScriptEnabled)
        assertFalse(view.settings.allowFileAccess)
        assertFalse(view.settings.allowContentAccess)
        assertEquals(100, view.settings.textZoom)
        assertEquals(ReaderWebView.PAGE_URL, shadowOf(view).lastLoadedUrl)
    }

    @Test
    fun onlyThePagesOwnFilesAndItsImagesAreServed() {
        show(storedArticle("a1"))
        val view = waitForPage()

        val page = intercept(view, ReaderWebView.PAGE_URL, isMainFrame = true)!!
        val policy = page.responseHeaders.getValue("Content-Security-Policy")
        assertTrue("default-src 'none'" in policy && "form-action 'none'" in policy)
        val base = Uri.parse(ReaderWebView.PAGE_URL)
        val css = intercept(view, base.buildUpon().path("/assets/reader.css").toString())!!
        assertEquals("text/css", css.mimeType)
        assertTrue("--base-size" in css.data.bufferedReader().readText())
        assertNull("from the network", intercept(view, "https://example.com/image.jpg"))
        for (url in listOf("https://appassets.androidplatform.net/x", "file:///etc/hosts", "content://a/b")) {
            assertEquals(url, 403, intercept(view, url)!!.statusCode)
        }
        // A navigation that got past everything else, a form say.
        assertEquals(403, intercept(view, "https://example.com/", isMainFrame = true)!!.statusCode)
    }

    @Test
    fun aLinkAsksWhatToDoAndTheTitleOpensTheArticle() {
        show(storedArticle("a1"))
        val view = waitForPage()

        for (url in listOf("intent://a#Intent;end", "javascript:alert(1)", "https://appassets.androidplatform.net/b")) {
            assertTrue(tapLink(view, url))
        }
        assertTrue("a redirect", tapLink(view, "https://www.example.org/b", hasGesture = false))
        compose.waitForIdle()
        compose.onNodeWithText("Open in Browser").assertDoesNotExist()

        assertTrue(tapLink(view, "https://www.example.org/b"))
        compose.onNodeWithText("example.org").assertIsDisplayed()
        compose.onNodeWithText("Copy Link").assertIsDisplayed()
        compose.onNodeWithText("Save to Reads").assertIsDisplayed()
        compose.onNodeWithText("Open in Browser").performClick()
        assertEquals("https://www.example.org/b", startedActivity().dataString)
        compose.waitForIdle()
        compose.onNodeWithText("Copy Link").assertDoesNotExist()

        assertTrue(tapLink(view, "https://example.com/a1"))
        assertEquals("https://example.com/a1", startedActivity().dataString)
    }

    /** An email's article has no web address to compare with, and a mail link neither. */
    @Test
    fun aMailOrPhoneLinkIsOpenedOrCopied() {
        show(storedArticle("a1").copy(url = "email://abc"))
        val view = waitForPage()

        tapLink(view, "mailto:ada@example.org?subject=Hello")
        compose.onNodeWithText("ada@example.org").assertIsDisplayed()
        compose.onNodeWithText("Save to Reads").assertDoesNotExist()
        compose.onNodeWithText("Copy").assertIsDisplayed()
        compose.onNodeWithText("Open").performClick()
        val mail = startedActivity()
        assertEquals(Intent.ACTION_SENDTO, mail.action)
        assertEquals("mailto:ada@example.org?subject=Hello", mail.dataString)
        compose.waitForIdle()

        tapLink(view, "tel:+442079460000")
        compose.onNodeWithText("+442079460000").assertIsDisplayed()
        compose.onNodeWithText("Open").performClick()
        val call = startedActivity()
        assertEquals(Intent.ACTION_DIAL, call.action)
        assertEquals("tel:+442079460000", call.dataString)
    }

    private fun assertProgress(isShown: Boolean) {
        compose.waitForIdle()
        compose.onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
            .assertCountEquals(if (isShown) 1 else 0)
    }

    private fun WebView.commitPage() = compose.runOnUiThread {
        shadowOf(this).webViewClient.onPageCommitVisible(this, ReaderWebView.PAGE_URL)
    }

    @Test
    fun theProgressIndicatorStaysUntilEachPageShows() {
        show(storedArticle("a1")) { storedArticle("a2") }
        val first = waitForPage()
        assertProgress(isShown = true)
        first.commitPage()
        assertProgress(isShown = false)

        loseRenderer(first)
        compose.waitForIdle()
        val second = waitForPage()
        assertProgress(isShown = true)
        second.commitPage()
        assertProgress(isShown = false)

        compose.onNodeWithContentDescription("Next Article").performClick()
        val next = waitForPage("a2")
        assertProgress(isShown = true)
        next.commitPage()
        assertProgress(isShown = false)
    }

    @Test
    fun theProgressIndicatorNeverStaysForever() {
        show(storedArticle("a1"))
        waitForPage()
        assertProgress(isShown = true)

        compose.mainClock.advanceTimeBy(31_000)

        assertProgress(isShown = false)
    }

    @Test
    fun aServicesScrollIsTheUsers() {
        var scrolls = 0
        val performed = mutableListOf<Int>()
        val provider = ScrollingNodeProvider(
            object : AccessibilityNodeProvider() {
                override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?) =
                    performed.add(action)
            },
        ) { scrolls += 1 }

        assertTrue(provider.performAction(1, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        provider.performAction(1, AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT, null)
        assertEquals(2, scrolls)
        provider.performAction(1, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        provider.performAction(1, AccessibilityNodeInfo.ACTION_CLICK, null)
        assertEquals(2, scrolls)
        assertEquals(4, performed.size)
    }

    @Suppress("DEPRECATION") // The constructor, which only a test has a use for.
    private fun loseRenderer(view: WebView): Boolean = compose.runOnUiThread {
        shadowOf(view).webViewClient.onRenderProcessGone(
            view,
            object : RenderProcessGoneDetail() {
                override fun didCrash() = false
                override fun rendererPriorityAtExit() = 0
            },
        )
    }

    @Test
    fun aLostRendererIsReplaced() {
        show(storedArticle("a1"))
        val view = waitForPage()

        val isHandled = loseRenderer(view)
        compose.waitForIdle()

        assertTrue(isHandled)
        assertTrue(shadowOf(view).wasDestroyCalled())
        assertNotSame(view, waitForPage())
    }

    @Test
    fun nextReplacesTheArticleInPlace() {
        show(storedArticle("a1")) { if (it == "a1") storedArticle("a2") else null }
        val first = waitForPage()

        compose.onNodeWithContentDescription("Next Article").performClick()

        waitForPage("a2")
        assertTrue(shadowOf(first).wasDestroyCalled())
        compose.onNodeWithContentDescription("Next Article").assertIsNotEnabled()

        restoration.emulateSavedInstanceStateRestore()

        waitForPage("a2")
    }

    @Test
    fun leavingTheScreenAndTheAppSaveThePosition() {
        runBlocking { harness.session.articles.upsertMany(listOf(storedArticle("a1"))) }
        show(storedArticle("a1"))
        val view = waitForPage()

        compose.runOnUiThread { view.onScroll(ReaderModel.Scroll(100.0, 100.0, 1000.0, true, true)) }
        compose.runOnUiThread { view.onScroll(ReaderModel.Scroll(200.0, 100.0, 1000.0, true, true)) }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        waitForSaved(0.2)

        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        val shown = waitForPage()
        compose.runOnUiThread { shown.onScroll(ReaderModel.Scroll(300.0, 100.0, 1000.0, true, true)) }
        compose.runOnUiThread { isShown = false }
        waitForSaved(0.3)
        compose.waitForIdle()
        assertTrue(shadowOf(shown).wasDestroyCalled())
    }

    @Test
    fun aFeedItemIsSavedToReadsAndTheReaderCloses() {
        show(storedArticle("a1").copy(list = ContentList.FEED))
        waitForPage()
        compose.onNodeWithContentDescription("Archive").assertDoesNotExist()
        compose.onNodeWithContentDescription("Next Article").assertDoesNotExist()

        compose.onNodeWithContentDescription("Favorite").performClick()
        compose.onNodeWithContentDescription("Remove from Favorites").assertIsDisplayed()
        compose.onNodeWithContentDescription("Save to Reads").performClick()

        waitUntil { backs == 1 }
    }

    @Test
    fun sharesTheArticlesLink() {
        show(storedArticle("a1"))

        compose.onNodeWithContentDescription("Share").performClick()

        @Suppress("DEPRECATION")
        val send = startedActivity().getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals("https://example.com/a1", send.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun aReportIsSentFromTheMenu() {
        show(storedArticle("a1"))
        waitForPage()

        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Report an issue with the article").performClick()
        waitForText("Send")
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNodeWithText("Images are missing or broken").performClick()
        compose.onNodeWithText("Send").performScrollTo().performClick()

        waitForText("Report sent")
        compose.onNodeWithText("Send").assertDoesNotExist()
    }

    @Test
    fun offlineWithoutABodySaysSo() {
        shadowOf(context.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val offline = Connectivity(context)
        assertFalse(offline.isOnline.value)
        compose.setContent {
            CairnTheme { ReaderScreen(storedArticle("a1"), harness.session, offline, null, onBack = {}) }
        }

        waitForText("Not available offline")
        assertNull(webView())
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
    }

    /** What a WebView answers `prefers-color-scheme` from. */
    @Test
    @Config(qualifiers = "night")
    fun theThemeIsDarkAtNight() = assertFalse(isLightTheme())

    @Test
    fun theThemeIsLightByDay() = assertTrue(isLightTheme())

    private fun isLightTheme(): Boolean {
        val theme = context.resources.newTheme().apply { applyStyle(R.style.Theme_CairnReader, true) }
        val value = TypedValue()
        assertTrue(theme.resolveAttribute(android.R.attr.isLightTheme, value, true))
        return value.data != 0
    }

    private fun startedActivity(): Intent =
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
            ?: shadowOf(compose.activity).nextStartedActivity

    /** For what the model's coroutines do, on the main looper, that no semantics show. */
    private fun waitUntil(condition: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private fun waitForSaved(fraction: Double) =
        waitUntil { runBlocking { harness.session.articles.getById("a1")?.scrollPosition } == fraction }
}
