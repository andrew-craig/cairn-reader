package com.cairnapp.cairnreader.features.reader

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What [ArticleWebView] does with its scroll position, apart from the web view: restores the saved
 * fraction as the content grows until the user scrolls, and tells the user's scrolling from the web
 * view's own. On iOS this is the `Coordinator` in `ArticleWebView.swift`, which can ask the scroll
 * view whether it is tracking, dragging or decelerating; a WebView does not say, so it is worked out
 * here from the touches and the time between scroll events. Main thread only.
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

    /** When the page last moved by the user's doing, for as long as it keeps moving. */
    private var lastMoved: Long? = null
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
        lastMoved = null
        lastSize = null
    }

    /** The page of [load] and its images have loaded, and the layout has reached the web view. */
    fun loadFinished(load: Int, now: Long) {
        if (load != loadCount) return
        hasLoaded = true
        restore()
        report(now)
    }

    /**
     * The page is about to be drawn: on every growth of the content moves to the saved position,
     * until the user scrolls. The fraction was measured on the finished layout, so only the last
     * growth puts it in the right place.
     */
    fun willDraw(now: Long) {
        val size = geometry().run { viewport to contentHeight }
        if (size == lastSize) return
        lastSize = size
        restore()
        report(now)
    }

    fun scrolled(now: Long) = report(now)

    fun touchDown(y: Float) {
        touchDownY = y
        // The finger stops a fling.
        lastMoved = null
    }

    fun touchMoved(y: Float, now: Long) {
        val start = touchDownY ?: return
        if (isDragging || abs(y - start) <= touchSlop) return
        isDragging = true
        hasDragged = true
        // An article that fits the screen does not move, and dragging it reads it to the end.
        report(now)
    }

    /** The finger is lifted, or its touch is cancelled. The page may go on in a fling. */
    fun touchUp(now: Long) {
        touchDownY = null
        if (!isDragging) return
        isDragging = false
        lastMoved = now
    }

    /** A mouse wheel, trackpad, key or pinch scrolls the page: the user's scroll, without a drag. */
    fun willScroll(now: Long) {
        hasDragged = true
        lastMoved = now
    }

    private fun restore() {
        val (_, viewport, contentHeight) = geometry()
        if (hasDragged || target <= 0 || viewport <= 0) return
        scrollTo((target * contentHeight).roundToInt().coerceAtMost(contentHeight - viewport).coerceAtLeast(0))
    }

    /**
     * Delivers a reading on a later turn of the main loop, unless the page was loaded again or its
     * renderer died by then: the page moves to the top with its renderer, which is not the reader's
     * doing.
     */
    private fun report(now: Long) {
        val (offset, viewport, contentHeight) = geometry()
        if (viewport <= 0 || contentHeight <= 0) return
        val scroll = ReaderModel.Scroll(
            offset.toDouble(), viewport.toDouble(), contentHeight.toDouble(), hasLoaded, isUserScrolling(now),
        )
        val load = loadCount
        post { if (load == loadCount) onScroll(scroll) }
    }

    /**
     * Whether a reading at [now] is of the user's scrolling: a drag, or the scroll events that follow
     * one (or a wheel or key) without a pause.
     */
    private fun isUserScrolling(now: Long): Boolean {
        if (isDragging) return true
        lastMoved = lastMoved?.takeIf { now - it <= SETTLE_MILLIS }?.let { now }
        return lastMoved != null
    }

    companion object {
        /** A fling reports every frame; after a longer pause a move is the web view's own. */
        const val SETTLE_MILLIS = 200L
    }
}
