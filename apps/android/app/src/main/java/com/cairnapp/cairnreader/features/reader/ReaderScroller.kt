package com.cairnapp.cairnreader.features.reader

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What [ArticleWebView] does with its scroll position, apart from the web view: restores the saved
 * fraction as the content grows until the user scrolls, and tells the user's scrolling from the web
 * view's own. On iOS this is the `Coordinator` in `ArticleWebView.swift`, which can ask the scroll
 * view whether it is tracking, dragging or decelerating; a WebView does not say, so it is worked out
 * here from the input: once the user has set the page moving, its moves are theirs until a finger goes
 * down, an anchor or another load moves it, or its layout changes. Not until it has been still for a
 * while: a fling can stall for longer than any pause between two scrolls. Main thread only.
 *
 * @param touchSlop how far a finger moves before it drags.
 * @param restoreFraction the fraction to restore when a page loads (read at each load, so a reload
 * restores where the reader was); 0 restores nothing.
 * @param scrollTo moves the page, which is reported back through [scrolled].
 * @param post runs its argument on a later turn of the main loop.
 */
class ReaderScroller(
    private val touchSlop: Int,
    private val restoreFraction: () -> Double,
    private val geometry: () -> Geometry,
    private val scrollTo: (Int) -> Unit,
    private val post: (() -> Unit) -> Unit,
    private val onScroll: (ReaderModel.Scroll) -> Unit,
) {
    /** The page's position and size in pixels. */
    data class Geometry(val offset: Int, val viewport: Int, val contentHeight: Int)

    /**
     * Counts the loads, so a reading is delivered only while the page it was taken from is the one
     * loaded.
     */
    var loadCount = 0
        private set
    private var target = 0.0
    private var hasLoaded = false

    /** The user has scrolled since the page started loading: the restore ends. */
    private var hasDragged = false
    private var isDragging = false

    /** Where the finger went down; null without one, and for one that was down before the load. */
    private var touchDownY: Float? = null

    /** The user set the page moving, and nothing else has moved it since; see the class. */
    private var isUserScrolling = false

    /** Counts the layouts, so a reading is not delivered once the layout it was taken from is gone. */
    private var layoutCount = 0
    private var lastSize: Pair<Int, Int>? = null

    /**
     * A page starts loading. A finger still down from the page before does not scroll this one: it
     * has no layout yet, which reads as the end of the article.
     */
    fun loadStarted() {
        loadCount += 1
        target = restoreFraction()
        hasLoaded = false
        hasDragged = false
        isDragging = false
        touchDownY = null
        isUserScrolling = false
        lastSize = null
    }

    /** The page of [load] and its images have loaded, and the layout has reached the web view. */
    fun loadFinished(load: Int) {
        if (load != loadCount) return
        hasLoaded = true
        restore()
    }

    /**
     * The page is about to be drawn: on every growth of the content moves to the saved position,
     * until the user scrolls. The fraction was measured on the finished layout, so only the last
     * growth puts it in the right place.
     */
    fun willDraw() {
        val size = size()
        if (size == lastSize) return
        lastSize = size
        layoutCount += 1
        restore()
    }

    fun scrolled() = report()

    /** A link to an anchor in the page moves it there: not the user's scroll, nor to be undone. */
    fun anchorJumped() {
        isUserScrolling = false
        target = 0.0
        // The reading of the jump, if it came first.
        layoutCount += 1
    }

    fun touchDown(y: Float) {
        touchDownY = y
        // The finger stops a fling.
        isUserScrolling = false
    }

    fun touchMoved(y: Float) {
        val start = touchDownY ?: return
        if (isDragging || abs(y - start) <= touchSlop) return
        isDragging = true
        willScroll()
        // An article that fits the screen does not move, and dragging it reads it to the end.
        report()
    }

    /** The finger is lifted, or its touch is cancelled. The page may go on in a fling. */
    fun touchUp() {
        touchDownY = null
        isDragging = false
    }

    /**
     * The user sets the page moving: a drag, a pinch, a mouse wheel, a trackpad, a key or an
     * accessibility service.
     */
    fun willScroll() {
        hasDragged = true
        isUserScrolling = true
    }

    private fun restore() {
        val (_, viewport, contentHeight) = geometry()
        if (hasDragged || target <= 0 || viewport <= 0) return
        scrollTo((target * contentHeight).roundToInt().coerceAtMost(contentHeight - viewport).coerceAtLeast(0))
    }

    /**
     * Delivers a reading on a later turn of the main loop, unless the page was loaded or laid out
     * again, or its renderer died, by then. A move that comes with a new layout (an image that lands
     * or goes) is the layout's, not the user's; the next one counts again.
     */
    private fun report() {
        val (offset, viewport, contentHeight) = geometry()
        if (viewport <= 0 || contentHeight <= 0) return
        val scroll = ReaderModel.Scroll(
            offset.toDouble(), viewport.toDouble(), contentHeight.toDouble(), hasLoaded,
            isUserScrolling && size() == lastSize,
        )
        val load = loadCount
        val layout = layoutCount
        post { if (load == loadCount && layout == layoutCount) onScroll(scroll) }
    }

    private fun size() = geometry().run { viewport to contentHeight }
}
