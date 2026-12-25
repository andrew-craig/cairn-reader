package com.cairnapp.cairnreader.features.reader

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityNodeProvider
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.webkit.WebViewAssetLoader
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

/**
 * The reader's web view: shows the page from [ReaderTemplate] with no JavaScript, never navigates
 * away (a link tap goes to [onLink]), restores the saved scroll fraction as the content grows until
 * the user scrolls, and reports the scroll geometry. A progress indicator covers the time until the
 * page shows, which on a slow device is seconds.
 *
 * @param restoreFraction the fraction to restore, read when a page loads.
 */
@Composable
fun ArticleWebView(
    html: String, restoreFraction: () -> Double, onScroll: (ReaderModel.Scroll) -> Unit, onLink: (Uri) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentRestoreFraction by rememberUpdatedState(restoreFraction)
    val currentOnScroll by rememberUpdatedState(onScroll)
    val currentOnLink by rememberUpdatedState(onLink)
    val background = MaterialTheme.colorScheme.background.toArgb()
    var lostRenderers by remember { mutableIntStateOf(0) }
    // A web view cannot be used again once its renderer is gone: another takes its place.
    key(lostRenderers) {
        var isPageVisible by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            // Whatever the web view reports, or does not.
            delay(PAGE_TIMEOUT)
            isPageVisible = true
        }
        Box(modifier, contentAlignment = Alignment.Center) {
            AndroidView(
                factory = { context ->
                    ReaderWebView(
                        context, background, { currentRestoreFraction() }, { currentOnScroll(it) },
                        { currentOnLink(it) },
                        onPageVisible = { isPageVisible = true }, onRendererGone = { lostRenderers += 1 },
                    )
                },
                // A web view can draw outside its bounds, over the app bar.
                Modifier.fillMaxSize().clipToBounds(),
                onRelease = WebView::destroy,
                update = { it.load(html) },
            )
            if (!isPageVisible) CircularProgressIndicator()
        }
    }
}

/** How long the progress indicator waits for the page to show. */
private val PAGE_TIMEOUT = 30.seconds

/** The view behind [ArticleWebView]; made in code only, for one screen. */
@SuppressLint("ViewConstructor")
class ReaderWebView(
    context: Context, background: Int, restoreFraction: () -> Double,
    internal val onScroll: (ReaderModel.Scroll) -> Unit, private val onLink: (Uri) -> Unit,
    private val onPageVisible: () -> Unit, private val onRendererGone: () -> Unit,
) : WebView(context), ViewTreeObserver.OnPreDrawListener {
    private val scroller: ReaderScroller = ReaderScroller(
        ViewConfiguration.get(context).scaledTouchSlop, restoreFraction,
        geometry = {
            ReaderScroller.Geometry(
                computeVerticalScrollOffset(), computeVerticalScrollExtent(), computeVerticalScrollRange(),
            )
        },
        scrollTo = { scrollTo(scrollX, it) },
        post = { post(it) },
        onScroll,
    )

    /** Read by [Client] on the web view's own thread. */
    @Volatile
    private var html: String? = null

    init {
        // With `wrap_content`, the default here, a web view lays the page out in a viewport of no height.
        layoutParams = LayoutParams(MATCH_PARENT, MATCH_PARENT)
        // Until the page has drawn its own, which is the same: no white flash in dark mode.
        setBackgroundColor(background)
        webViewClient = Client(WebViewAssetLoader.Builder().addPathHandler(ASSETS_PATH, assets(context)).build())
        // `cleaned_html` is sanitised by the server; no script runs all the same (the default), and
        // the page has no way to the device's files.
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        // `--base-size` has the user's font size already; the default applies it once more.
        settings.textZoom = 100
        // Pinch to zoom, for wide tables and images.
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
    }

    /** Loads [html] unless it is already shown, and starts restoring the saved position. */
    fun load(html: String) {
        if (html == this.html) return
        this.html = html
        scroller.loadStarted()
        loadUrl(PAGE_URL)
    }

    // region Scrolling

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(this)
        super.onDetachedFromWindow()
    }

    override fun onPreDraw(): Boolean {
        scroller.willDraw()
        return true
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (t != oldt) scroller.scrolled()
    }

    // The touches are only watched; the web view makes the clicks of them.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> scroller.touchDown(event.y)
            MotionEvent.ACTION_POINTER_DOWN -> scroller.willScroll()
            MotionEvent.ACTION_MOVE -> scroller.touchMoved(event.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> scroller.touchUp()
        }
        return super.onTouchEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL && event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) {
            scroller.willScroll()
        }
        return super.onGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode in SCROLL_KEYS) scroller.willScroll()
        return super.dispatchKeyEvent(event)
    }

    /** Accessibility services act on the page through this, without a touch. */
    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? =
        super.getAccessibilityNodeProvider()?.let { ScrollingNodeProvider(it) { scroller.willScroll() } }

    // endregion
    // region Navigation

    private inner class Client(private val assets: WebViewAssetLoader) : WebViewClient() {
        /**
         * Nothing navigates: a tapped web, mail or phone link goes to [onLink]; a redirect the page
         * makes itself and any other scheme go nowhere. The page's own anchors move within it and are not asked about,
         * nor are forms, which its Content-Security-Policy blocks.
         */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = ReaderTemplate.linkURL(request.url.toString())
            if (url != null && url.host != HOST && request.isForMainFrame && request.hasGesture()) onLink(url)
            return true
        }

        /**
         * The page and its stylesheet and fonts come from the app; only what the article embeds is
         * fetched from the network.
         */
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url
            return when {
                request.isForMainFrame -> html?.takeIf { url == PAGE_URL.toUri() }?.let(::page) ?: blocked()
                url.host == HOST -> assets.shouldInterceptRequest(url) ?: blocked()
                url.scheme == "https" || url.scheme == "http" -> null
                else -> blocked()
            }
        }

        /** The page's first content is drawn next. */
        override fun onPageCommitVisible(view: WebView, url: String) = onPageVisible()

        /** An anchor in the page was followed: nothing else changes the address without loading the page. */
        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            if (url.startsWith("$PAGE_URL#")) scroller.anchorJumped()
        }

        /**
         * The page and its images have loaded. Their layout may not have reached the web view yet, so
         * the readings count from when it has.
         */
        override fun onPageFinished(view: WebView, url: String) {
            onPageVisible()
            postVisualStateCallback(scroller.loadCount.toLong(), object : VisualStateCallback() {
                override fun onComplete(requestId: Long) =
                    scroller.loadFinished(requestId.toInt())
            })
        }

        /** The renderer crashed or was killed for its memory. Unhandled, it takes the app with it. */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // Drops the readings that are on their way.
            scroller.loadStarted()
            onRendererGone()
            return true
        }
    }

    // endregion

    companion object {
        /** Reserved for [WebViewAssetLoader]: no request to it reaches the network. */
        const val HOST = WebViewAssetLoader.DEFAULT_DOMAIN
        private const val ASSETS_PATH = "/assets/"

        /** Beside `reader.css`, which the page links to by name. */
        const val PAGE_URL = "https://$HOST${ASSETS_PATH}article"

        /** Images and media, and the page's own styles: no scripts, frames, forms or other requests. */
        private const val CONTENT_SECURITY_POLICY =
            "default-src 'none'; img-src https: http: data:; media-src https: http:; " +
                "style-src 'self' 'unsafe-inline'; font-src 'self'; form-action 'none'; base-uri 'none'"

        private val SCROLL_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END, KeyEvent.KEYCODE_SPACE,
        )

        private fun assets(context: Context) = WebViewAssetLoader.AssetsPathHandler(context)

        private fun page(html: String) = WebResourceResponse(
            "text/html", "utf-8", 200, "OK",
            mapOf(
                "Content-Security-Policy" to CONTENT_SECURITY_POLICY,
                "Cache-Control" to "no-store",
                // The hosts of images are not told of the app.
                "Referrer-Policy" to "no-referrer",
            ),
            html.byteInputStream(),
        )

        private fun blocked() =
            WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), "".byteInputStream())
    }
}

/**
 * The web view's own [provider], telling when a service scrolls the page or moves on to its next
 * element, which scrolls to it. A service moving its focus directly is not told: it also does so by
 * itself, when a page opens.
 */
internal class ScrollingNodeProvider(
    private val provider: AccessibilityNodeProvider, private val onScroll: () -> Unit,
) : AccessibilityNodeProvider() {
    override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
        if (action in SCROLL_ACTIONS) onScroll()
        return provider.performAction(virtualViewId, action, arguments)
    }

    override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? =
        provider.createAccessibilityNodeInfo(virtualViewId)

    override fun addExtraDataToAccessibilityNodeInfo(
        virtualViewId: Int, info: AccessibilityNodeInfo, extraDataKey: String, arguments: Bundle?,
    ) = provider.addExtraDataToAccessibilityNodeInfo(virtualViewId, info, extraDataKey, arguments)

    override fun findAccessibilityNodeInfosByText(text: String, virtualViewId: Int): List<AccessibilityNodeInfo>? =
        provider.findAccessibilityNodeInfosByText(text, virtualViewId)

    override fun findFocus(focus: Int): AccessibilityNodeInfo? = provider.findFocus(focus)

    companion object {
        private val SCROLL_ACTIONS = setOf(
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
            AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT, AccessibilityNodeInfo.ACTION_PREVIOUS_HTML_ELEMENT,
            AccessibilityAction.ACTION_SCROLL_UP.id, AccessibilityAction.ACTION_SCROLL_DOWN.id,
            AccessibilityAction.ACTION_PAGE_UP.id, AccessibilityAction.ACTION_PAGE_DOWN.id,
        )
    }
}
