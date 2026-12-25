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
        scroller.willDraw()
        scroller.loadFinished(scroller.loadCount)
        runPosted()
    }

    fun scrollBy(distance: Int) {
        offset += distance
        scroller.scrolled()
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

    /** Whether the page moving counts as the user's scrolling. */
    private fun movesByTheUser(): Boolean {
        page.scrollBy(10)
        page.runPosted()
        return readings.last().isUserScrolling
    }

    private fun drag() {
        page.scroller.touchDown(500f)
        page.scroller.touchMoved(480f)
    }

    @Test
    fun theSavedPositionIsRestoredOnEachGrowthOfTheContent() {
        restoreFraction = 0.5
        page.scroller.loadStarted()
        page.contentHeight = 1000
        page.scroller.willDraw()
        assertEquals("no further than the end", 1000 - FakePage.VIEWPORT, page.offset)

        page.contentHeight = 4000
        page.scroller.willDraw()
        assertEquals(2000, page.offset)

        // An image that lands after the page has loaded.
        page.scroller.loadFinished(page.scroller.loadCount)
        page.contentHeight = 5000
        page.scroller.willDraw()
        assertEquals(2500, page.offset)
        page.runPosted()
        assertTrue(readings.none { it.isUserScrolling })
    }

    @Test
    fun aDragEndsTheRestore() {
        restoreFraction = 0.5
        page.load(contentHeight = 4000)
        drag()
        page.scrollBy(-500)
        page.scroller.touchUp()

        page.contentHeight = 8000
        page.scroller.willDraw()

        assertEquals(1500, page.offset)
    }

    @Test
    fun aTapIsNotADrag() {
        restoreFraction = 0.5
        page.load(contentHeight = 4000)
        page.scroller.touchDown(500f)
        page.scroller.touchMoved(505f)
        page.scroller.touchUp()

        // An anchor in the page.
        assertFalse(movesByTheUser())
    }

    /**
     * However long the fling stalls (a slow device can take a second between two frames), until a
     * finger goes down.
     */
    @Test
    fun aDragAndTheFlingAfterItAreTheUsers() {
        page.load(contentHeight = 40_000)
        drag()
        assertTrue(movesByTheUser())
        page.scroller.touchUp()
        assertTrue(movesByTheUser())
        assertTrue(movesByTheUser())

        page.scroller.touchDown(500f)
        assertFalse(movesByTheUser())
        page.scroller.touchUp()
        assertFalse(movesByTheUser())
    }

    /** A keyboard or a screen reader follows it without a touch. */
    @Test
    fun aJumpToAnAnchorIsNotTheUsersAndStays() {
        restoreFraction = 0.5
        page.load(contentHeight = 4000)
        page.scroller.anchorJumped()
        assertFalse(movesByTheUser())
        page.contentHeight = 8000
        page.scroller.willDraw()
        assertEquals("the restore has ended", 2010, page.offset)

        page.scroller.willScroll()
        assertTrue(movesByTheUser())
        // The page moves before it says so.
        readings.clear()
        page.scrollBy(1000)
        page.scroller.anchorJumped()
        page.runPosted()
        assertTrue(readings.isEmpty())
        assertFalse(movesByTheUser())
    }

    /** An image that lands above moves the text down; the fling goes on. */
    @Test
    fun aMoveThatComesWithANewLayoutIsNotTheUsers() {
        page.load(contentHeight = 4000)
        drag()
        page.scroller.touchUp()
        page.contentHeight = 4500
        assertFalse(movesByTheUser())
        page.scroller.willDraw()

        assertTrue(movesByTheUser())
    }

    @Test
    fun aWheelOrAKeyIsTheUsers() {
        restoreFraction = 0.5
        page.load(contentHeight = 4000)

        page.scroller.willScroll()

        assertTrue(movesByTheUser())
        page.contentHeight = 8000
        page.scroller.willDraw()
        assertEquals("the restore has ended", 2010, page.offset)
    }

    /** The web view has nothing to scroll, but dragging it reads the article to its end. */
    @Test
    fun aDragOverAShortArticleReachesItsEnd() {
        page.load(contentHeight = FakePage.VIEWPORT)

        drag()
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
        page.scroller.loadFinished(first)
        drag()
        page.runPosted()
        assertFalse(readings.last().hasLoaded)

        page.scroller.loadFinished(page.scroller.loadCount)
        page.scrollBy(10)
        page.runPosted()
        assertTrue(readings.last().hasLoaded)
    }

    @Test
    fun aFingerDownFromBeforeTheLoadDoesNotScrollThePage() {
        page.load(contentHeight = 4000)
        drag()
        page.load(contentHeight = 4000)

        page.scroller.touchMoved(100f)

        assertFalse(movesByTheUser())
    }
}
