package com.cairnapp.cairnreader.features.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A page of a web view 672 pixels high, moved by the scroller and by the test. */
class FakePage(onScroll: (ReaderModel.Scroll) -> Unit, restoreFraction: () -> Double) {
    var offset = 0
        private set
    var contentHeight = VIEWPORT
    private val posted = ArrayDeque<() -> Unit>()

    val scroller: ReaderScroller = ReaderScroller(
        touchSlop = 8, restoreFraction, { ReaderScroller.Geometry(offset, VIEWPORT, contentHeight) },
        scrollTo = { offset = it }, post = { posted += it }, onScroll,
    )

    /** Loads a page and lays it out. */
    fun load(contentHeight: Int) {
        scroller.loadStarted()
        this.contentHeight = contentHeight
        scroller.willDraw(now = 0)
        scroller.loadFinished(scroller.loadCount, now = 0)
        runPosted()
    }

    fun scrollBy(distance: Int, now: Long) {
        offset += distance
        scroller.scrolled(now)
    }

    fun runPosted() {
        while (posted.isNotEmpty()) posted.removeFirst()()
    }

    companion object {
        const val VIEWPORT = 672
    }
}

/** The rules for which readings of the web view's position count; iOS asks its scroll view. */
class ReaderScrollerTests {
    private val readings = mutableListOf<ReaderModel.Scroll>()
    private var restoreFraction = 0.0
    private val page = FakePage({ readings += it }) { restoreFraction }

    /** Whether the page moving at [now] counts as the user's scrolling. */
    private fun movesByTheUser(now: Long): Boolean {
        page.scrollBy(10, now)
        page.runPosted()
        return readings.last().isUserScrolling
    }

    private fun drag(now: Long) {
        page.scroller.touchDown(500f)
        page.scroller.touchMoved(480f, now)
    }

    @Test
    fun theSavedPositionIsRestoredOnEachGrowthOfTheContent() {
        restoreFraction = 0.5
        page.scroller.loadStarted()
        page.contentHeight = 1000
        page.scroller.willDraw(now = 0)
        assertEquals("no further than the end", 1000 - FakePage.VIEWPORT, page.offset)

        page.contentHeight = 4000
        page.scroller.willDraw(now = 1)
        assertEquals(2000, page.offset)

        // An image that lands after the page has loaded.
        page.scroller.loadFinished(page.scroller.loadCount, now = 2)
        page.contentHeight = 5000
        page.scroller.willDraw(now = 3)
        assertEquals(2500, page.offset)
        page.runPosted()
        assertTrue(readings.none { it.isUserScrolling })
    }

    @Test
    fun aDragEndsTheRestore() {
        restoreFraction = 0.5
        page.load(contentHeight = 4000)
        drag(now = 1)
        page.scrollBy(-500, now = 2)
        page.scroller.touchUp(now = 3)

        page.contentHeight = 8000
        page.scroller.willDraw(now = 10_000)

        assertEquals(1500, page.offset)
    }

    @Test
    fun aTapIsNotADrag() {
        restoreFraction = 0.5
        page.load(contentHeight = 4000)
        page.scroller.touchDown(500f)
        page.scroller.touchMoved(505f, now = 1)
        page.scroller.touchUp(now = 2)

        // An anchor in the page.
        assertFalse(movesByTheUser(now = 3))
    }

    @Test
    fun aDragAndTheFlingAfterItAreTheUsers() {
        page.load(contentHeight = 40_000)
        drag(now = 0)
        assertTrue(movesByTheUser(now = 1_000))
        page.scroller.touchUp(now = 1_010)
        for (now in 1_016L..3_000L step 16) assertTrue(movesByTheUser(now))

        // After the fling has come to rest.
        assertFalse(movesByTheUser(now = 3_500))
        assertFalse(movesByTheUser(now = 3_510))
    }

    @Test
    fun aWheelOrAKeyIsTheUsers() {
        restoreFraction = 0.5
        page.load(contentHeight = 4000)

        page.scroller.willScroll(now = 100)

        assertTrue(movesByTheUser(now = 120))
        page.contentHeight = 8000
        page.scroller.willDraw(now = 1_000)
        assertEquals("the restore has ended", 2010, page.offset)
    }

    /** The web view has nothing to scroll, but dragging it reads the article to its end. */
    @Test
    fun aDragOverAShortArticleReachesItsEnd() {
        page.load(contentHeight = FakePage.VIEWPORT)

        drag(now = 1)
        page.runPosted()

        val reading = readings.last()
        assertTrue(reading.hasLoaded && reading.isUserScrolling)
        assertEquals(reading.contentHeight, reading.offset + reading.viewport, 0.0)
    }

    @Test
    fun nothingHasLoadedUntilTheCurrentPageHas() {
        page.scroller.loadStarted()
        val first = page.scroller.loadCount
        page.scroller.loadStarted()
        page.scroller.loadFinished(first, now = 0)
        drag(now = 1)
        page.runPosted()
        assertFalse(readings.last().hasLoaded)

        page.scroller.loadFinished(page.scroller.loadCount, now = 2)
        page.runPosted()
        assertTrue(readings.last().hasLoaded)
    }

    @Test
    fun aFingerDownFromBeforeTheLoadDoesNotScrollThePage() {
        page.load(contentHeight = 4000)
        drag(now = 0)
        page.load(contentHeight = 4000)

        page.scroller.touchMoved(100f, now = 1)

        assertFalse(movesByTheUser(now = 2))
    }
}
