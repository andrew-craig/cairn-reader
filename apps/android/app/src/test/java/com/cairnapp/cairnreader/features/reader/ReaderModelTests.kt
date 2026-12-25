package com.cairnapp.cairnreader.features.reader

import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.room.useWriterConnection
import com.cairnapp.cairnreader.app.CairnColors
import com.cairnapp.cairnreader.app.DarkColors
import com.cairnapp.cairnreader.app.LightColors
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.relativeDayLabel
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.Fixtures
import com.cairnapp.cairnreader.support.MainDispatcherRule
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.SyncFixtures
import com.cairnapp.cairnreader.support.SyncHarness
import com.cairnapp.cairnreader.support.context
import com.cairnapp.cairnreader.support.date
import com.cairnapp.cairnreader.support.eventually
import com.cairnapp.cairnreader.support.storedArticle
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The reader's server: details (optionally held until released), PATCHes and the Reads first page,
 * all unreachable while offline.
 */
private class ReaderServer {
    @Volatile var online = true

    /** While true, a detail request waits. */
    @Volatile var holdDetail = false
    @Volatile var patch: StubServer.Reply = SyncFixtures.ok
    @Volatile var page = SyncFixtures.readsPage(emptyList())
    @Volatile var add: StubServer.Reply = StubServer.offline

    fun stub() = StubServer { request ->
        while (holdDetail && request.method == "GET") Thread.sleep(5)
        val id = request.url.pathSegments.last()
        when {
            !online -> StubServer.offline
            request.method == "PATCH" -> patch
            request.method == "POST" -> add
            id == "user-1" -> StubServer.json(200, page)
            else -> StubServer.json(200, SyncFixtures.detail(id))
        }
    }
}

private fun article(
    id: String = "a1", list: ContentList = ContentList.READS, isRead: Boolean = false, content: String? = null,
    contentHash: String? = null, scrollPosition: Double? = null,
) = storedArticle(id).copy(
    list = list, isRead = isRead, content = content, contentHash = contentHash, scrollPosition = scrollPosition,
)

private fun scroll(offset: Double, isUserScrolling: Boolean = true) =
    ReaderModel.Scroll(offset, viewport = 100.0, contentHeight = 1000.0, hasLoaded = true, isUserScrolling)

@RunWith(AndroidJUnit4::class)
class ReaderModelTests {
    @get:Rule
    val main = MainDispatcherRule()

    private val server = ReaderServer()
    private val harness = SyncHarness(server.stub())

    private fun makeModel(article: Article, saveInterval: Duration = ReaderModel.SAVE_INTERVAL) =
        ReaderModel(article, harness.session, saveInterval)

    /** [test] with real time: a delay in it does not run the model's own. */
    private fun test(test: suspend () -> Unit) = runBlocking { test() }

    private suspend fun store(vararg articles: Article) = harness.session.articles.upsertMany(articles.toList())

    private suspend fun stored(id: String = "a1") = harness.session.articles.getById(id)

    /** The queued outbox payloads by field. */
    private suspend fun outbox(): Map<String, String> =
        harness.session.database.tables().outbox().list().associate { it.field.rawValue to it.payload }

    private val detailRequests: Int get() = harness.requests.count { it == "GET a1" }

    /** Runs [ReaderModel.follow] as the screen does, until the model is cleared. */
    private fun ReaderModel.startFollowing() = apply { viewModelScope.launch { follow() } }

    // region Body

    @Test
    fun aStoredBodyShowsWithoutWaitingForTheFetch() = test {
        store(article(content = "<p>Cached</p>"))
        server.holdDetail = true
        val model = makeModel(article()).startFollowing()
        val loading = model.viewModelScope.launch { model.loadBody(isOnline = true) }

        eventually { model.article.content == "<p>Cached</p>" && detailRequests == 1 }
        assertEquals(ReaderModel.Display.ARTICLE, model.display)

        server.holdDetail = false
        loading.join()
    }

    @Test
    fun aStoredBodyWithTheRoutesHashIsNotFetched() = test {
        store(article(content = "<p>Current</p>", contentHash = "hash-1"))
        val model = makeModel(article(contentHash = "hash-1"))

        model.loadBody(isOnline = true)

        // At once, without waiting for `follow`: the page would show without its body.
        assertEquals("<p>Current</p>", model.article.content)
        assertTrue(harness.requests.isEmpty())
    }

    @Test
    fun aStoredBodyWithAnotherHashIsShownAndRefetched() = test {
        store(article(content = "<p>Stale</p>", contentHash = "hash-1"))
        server.holdDetail = true
        val model = makeModel(article(contentHash = "hash-2")).startFollowing()
        val loading = model.viewModelScope.launch { model.loadBody(isOnline = true) }

        eventually { model.article.content == "<p>Stale</p>" && detailRequests == 1 }

        server.holdDetail = false
        loading.join()
        assertEquals(SyncFixtures.body("a1"), model.article.content)
        assertEquals(SyncFixtures.body("a1"), stored()?.content)
    }

    @Test
    fun offlineWithNoStoredBodyIsUnavailable() = test {
        val model = makeModel(article(list = ContentList.FEED))

        model.loadBody(isOnline = false)

        assertEquals(ReaderModel.Display.UNAVAILABLE_OFFLINE, model.display)
        assertTrue(harness.requests.isEmpty())
    }

    @Test
    fun offlineWithAStoredBodyShowsIt() = test {
        store(article(content = "<p>Cached</p>"))
        val model = makeModel(article())

        model.loadBody(isOnline = false)

        assertEquals("<p>Cached</p>", model.article.content)
        assertEquals(ReaderModel.Display.ARTICLE, model.display)
        assertTrue(harness.requests.isEmpty())
    }

    @Test
    fun reconnectingRetriesWithTheSpinner() = test {
        val model = makeModel(article(list = ContentList.FEED))
        model.loadBody(isOnline = false)
        assertEquals(ReaderModel.Display.UNAVAILABLE_OFFLINE, model.display)

        server.holdDetail = true
        val loading = model.viewModelScope.launch { model.loadBody(isOnline = true) }
        eventually { detailRequests == 1 }
        assertEquals(ReaderModel.Display.LOADING, model.display)

        server.holdDetail = false
        loading.join()
        assertEquals(ReaderModel.Display.ARTICLE, model.display)
        assertEquals(SyncFixtures.body("a1"), model.article.content)
    }

    /** A rotation cancels the load and starts another: no page without its body in between. */
    @Test
    fun aCancelledLoadKeepsTheSpinner() = test {
        server.holdDetail = true
        val model = makeModel(article(list = ContentList.FEED))
        val loading = model.viewModelScope.launch { model.loadBody(isOnline = true) }
        eventually { detailRequests == 1 }

        loading.cancel()
        server.holdDetail = false
        loading.join()

        assertEquals(ReaderModel.Display.LOADING, model.display)
    }

    // endregion
    // region Following the store

    @Test
    fun aStoredArticleShowsAFavouriteChangedElsewhere() = test {
        store(article())
        val model = makeModel(article()).startFollowing()

        harness.session.articles.updateUserState("a1", isFavorite = true)

        eventually { model.article.isFavorite }
    }

    @Test
    fun aRejectedFavouriteShowsTheServersValueAfterTheResync() = test {
        server.patch = StubServer.json(422, AuthFixtures.errorBody("nope"))
        server.page = SyncFixtures.readsPage(listOf("a1"))
        store(article())
        val model = makeModel(article()).startFollowing()

        model.toggleFavorite()

        eventually { "GET user-1" in harness.requests }
        eventually { !model.article.isFavorite }
        assertTrue("PATCH a1" in harness.requests)
        assertTrue(outbox().isEmpty())
    }

    @Test
    fun anUnstoredArticleKeepsItsOwnEdits() = test {
        server.online = false
        val model = makeModel(article(list = ContentList.FEED)).startFollowing()

        model.toggleFavorite()

        assertTrue(model.article.isFavorite)
        assertEquals("""{"is_favorite":true}""", outbox()["is_favorite"])
    }

    // endregion
    // region Toolbar

    @Test
    fun archiveQueuesTheArchiveAndPops() = test {
        server.online = false
        store(article())
        val model = makeModel(article())

        model.archive()

        assertTrue(model.isFinished)
        assertNull(stored())
        assertEquals("""{"status":"archived"}""", outbox()["status"])
    }

    /** The screen pops at once, and its model is cleared before the database has answered. */
    @Test
    fun anArchiveOutlivesTheScreen() = test {
        server.online = false
        store(article())
        val model = makeModel(article())

        model.viewModelScope.launch { model.archive() }
        model.viewModelScope.cancel()

        eventually { outbox()["status"] == """{"status":"archived"}""" }
    }

    @Test
    fun saveToReadsQueuesTheMoveAndPops() = test {
        server.online = false
        val model = makeModel(article(list = ContentList.FEED))

        model.saveToReads()

        assertTrue(model.isFinished)
        assertNotNull(stored())
        assertEquals(mapOf("list" to """{"list":"reads"}"""), outbox())
    }

    @Test
    fun aFailedSaveToReadsKeepsTheReaderOpenAndCanBeRetried() = test {
        server.online = false
        val model = makeModel(article(list = ContentList.FEED))
        sql("CREATE TRIGGER fail BEFORE INSERT ON outbox BEGIN SELECT RAISE(ABORT, 'full'); END")

        model.saveToReads()

        assertFalse(model.isFinished)
        assertEquals("Failed to save to Reads", model.alert)

        sql("DROP TRIGGER fail")
        model.saveToReads()

        assertTrue(model.isFinished)
        assertEquals(mapOf("list" to """{"list":"reads"}"""), outbox())
    }

    @Test
    fun savingALinkIsReported() = test {
        val model = makeModel(article())

        model.saveLink("https://example.org/b")
        assertEquals("Failed to save link. Please try again.", model.alert)
        assertEquals(0, model.savedLinks)

        server.add = StubServer.json(200, Fixtures.addPage)
        model.saveLink("https://example.org/b")
        assertEquals("Link saved to your reading list.", model.alert)
        assertEquals(1, model.savedLinks)
    }

    // endregion
    // region Progress

    @Test
    fun progressIsNotTrackedForFeedItems() = test {
        server.online = false
        val model = makeModel(article(list = ContentList.FEED))

        model.markReadingIfNeeded()
        model.scrolled(scroll(900.0))
        model.leave()

        assertFalse(model.tracksProgress)
        delay(50.milliseconds)
        assertTrue(outbox().isEmpty())
        // But a page loaded again, after a rotation say, is where it was.
        assertEquals(0.9, model.restoreFraction, 0.0)
    }

    @Test
    fun openingAnUnreadReadsItemMarksItReadingOnce() = test {
        server.online = false
        store(article())
        val model = makeModel(article())

        model.markReadingIfNeeded()
        assertEquals("""{"status":"reading"}""", outbox()["status"])

        model.scrolled(scroll(900.0))
        eventually { outbox()["status"] == """{"status":"completed"}""" }
        // Appearing again (another tab and back) does not undo the completion.
        model.markReadingIfNeeded()
        assertEquals("""{"status":"completed"}""", outbox()["status"])
    }

    @Test
    fun aReadItemIsNotMarkedReading() = test {
        server.online = false
        val model = makeModel(article(isRead = true))

        model.markReadingIfNeeded()

        assertTrue(outbox().isEmpty())
    }

    /** After process death the route has the progress it was opened with, the store what was read since. */
    @Test
    fun aRestoredRouteTakesTheStoresProgress() = test {
        server.online = false
        store(article(isRead = true, scrollPosition = 0.9))
        val model = makeModel(article(scrollPosition = 0.1))

        model.markReadingIfNeeded()

        assertTrue(outbox().isEmpty())
        assertEquals(0.9, model.restoreFraction, 0.0)
    }

    @Test
    fun completionFiresOnceAt95Percent() = test {
        server.online = false
        store(article())
        val model = makeModel(article())

        model.scrolled(scroll(840.0)) // (840 + 100) / 1000 = 0.94
        delay(50.milliseconds)
        assertEquals(false, stored()?.isRead)

        model.scrolled(scroll(850.0))
        eventually { outbox()["status"] == """{"status":"completed"}""" }
        val readAt = stored()?.readAt
        assertNotNull(readAt)

        delay(20.milliseconds)
        model.scrolled(scroll(900.0))
        delay(50.milliseconds)
        assertEquals(readAt, stored()?.readAt)
    }

    /**
     * The rule "do not persist the pre-restore offset": readings the user did not scroll to (the web
     * view's restore) neither save nor complete, and leaving without a confirmed position saves
     * nothing.
     */
    @Test
    fun thePreRestoreOffsetIsNeverSaved() = test {
        server.online = false
        store(article(scrollPosition = 0.5))
        val model = makeModel(article(scrollPosition = 0.5))

        model.scrolled(scroll(0.0, isUserScrolling = false))
        model.scrolled(scroll(900.0, isUserScrolling = false))
        model.leave()

        delay(50.milliseconds)
        assertTrue(outbox().isEmpty())
        assertEquals(0.5, stored()?.scrollPosition)
        assertEquals(0.5, model.restoreFraction, 0.0)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun scrollSavesAreThrottledWithATrailingSave() = test {
        // The end of the interval comes when the test says so.
        val dispatcher = UnconfinedTestDispatcher()
        Dispatchers.resetMain()
        Dispatchers.setMain(dispatcher)
        server.online = false
        store(article())
        val model = makeModel(article(), saveInterval = 60.seconds)

        model.scrolled(scroll(100.0))
        model.scrolled(scroll(200.0))
        model.scrolled(scroll(300.0))

        // The leading save writes the first reading; the rest wait for the trailing save.
        eventually { outbox()["scroll_position"] == """{"scroll_position":0.1}""" }
        delay(50.milliseconds)
        assertEquals("""{"scroll_position":0.1}""", outbox()["scroll_position"])

        dispatcher.scheduler.advanceTimeBy(61.seconds)
        eventually { outbox()["scroll_position"] == """{"scroll_position":0.3}""" }
        assertEquals(0.3, stored()?.scrollPosition)
    }

    @Test
    fun leavingSavesTheLastPosition() = test {
        server.online = false
        store(article())
        val model = makeModel(article(), saveInterval = 60.seconds)

        model.scrolled(scroll(100.0))
        model.scrolled(scroll(400.0))
        model.leave()

        assertEquals(0.4, stored()?.scrollPosition)
    }

    /**
     * The web view reports readings at load, before the page has its layout, when the content height
     * is about the viewport's and the reading looks like the end of the article. Until the page has
     * loaded, and while the user is not scrolling, no reading completes the article or saves a
     * position.
     */
    @Test
    fun aPreLayoutReadingNeitherCompletesNorSaves() = test {
        server.online = false
        store(article())
        val model = makeModel(article())

        for ((hasLoaded, isUserScrolling) in listOf(false to false, true to false, false to true)) {
            model.scrolled(ReaderModel.Scroll(0.0, 700.0, 701.0, hasLoaded, isUserScrolling))
        }
        model.leave()

        delay(50.milliseconds)
        assertTrue(outbox().isEmpty())
        assertEquals(false, stored()?.isRead)
        assertNull(stored()?.scrollPosition)
        assertEquals(0.0, model.restoreFraction, 0.0)
    }

    /**
     * A part scroll saves its fraction without completing the article (the row shows it started), and
     * reopening the article restores that fraction.
     */
    @Test
    fun aPartScrollIsSavedAndReopeningRestoresIt() = test {
        server.online = false
        store(article())
        val model = makeModel(article())

        // The page's load reports first, then the user drags to 40%.
        model.scrolled(ReaderModel.Scroll(0.0, 700.0, 700.0, hasLoaded = true, isUserScrolling = false))
        model.scrolled(scroll(400.0))
        model.leave()

        val saved = stored()!!
        assertEquals(0.4, saved.scrollPosition)
        assertTrue(saved.isPartiallyRead)
        assertNull(outbox()["status"])
        assertEquals(0.4, makeModel(saved).restoreFraction, 0.0)
    }

    /**
     * A move to the top that the web view makes by itself (losing its renderer, say) is not the
     * user's, even after the user has dragged: the position the reader had is kept.
     */
    @Test
    fun aScrollResetByWebKitAfterADragKeepsThePosition() = test {
        server.online = false
        store(article(scrollPosition = 0.5))
        val model = makeModel(article(scrollPosition = 0.5))
        val page = FakePage(model::scrolled) { model.restoreFraction }
        page.load(contentHeight = 24130)
        assertEquals(12065, page.offset)
        page.scroller.touchDown(500f)
        page.scroller.touchMoved(400f)
        page.scroller.touchUp()

        page.scrollBy(-page.offset)
        page.contentHeight = 874
        page.scroller.willDraw()
        page.runPosted()
        model.leave()

        delay(50.milliseconds)
        assertTrue(outbox().isEmpty())
        assertEquals(0.5, stored()?.scrollPosition)
        assertEquals(0.5, model.restoreFraction, 0.0)
    }

    /**
     * When the renderer dies with the user's finger on the page, a move to the top reads as the user
     * scrolling, and so does the reloaded page before its layout, which looks like the end of the
     * article: the position is kept and the article is not completed.
     */
    @Test
    fun aContentProcessDeathDuringADragKeepsThePosition() = test {
        server.online = false
        store(article(scrollPosition = 0.4))
        val model = makeModel(article(scrollPosition = 0.4))
        val page = FakePage(model::scrolled) { model.restoreFraction }
        page.load(contentHeight = 24130)
        page.scroller.touchDown(500f)
        page.scroller.touchMoved(400f)
        page.scrollBy(12065 - page.offset)
        page.runPosted()
        assertEquals(0.5, model.restoreFraction, 0.0)

        // The move to the top, then the news of the renderer's death.
        page.scrollBy(-page.offset)
        page.scroller.loadStarted()
        page.runPosted()
        // The reloaded page, with the finger still down.
        page.contentHeight = 672
        page.scroller.loadFinished(page.scroller.loadCount)
        page.scroller.touchMoved(300f)
        page.scroller.scrolled()
        page.runPosted()
        model.leave()

        assertEquals(0.5, model.restoreFraction, 0.0)
        assertEquals(0.5, stored()?.scrollPosition)
        assertNull(outbox()["status"])
    }

    // endregion

    private suspend fun sql(statement: String) =
        harness.session.database.tables().useWriterConnection { connection ->
            connection.usePrepared(statement) { it.step() }
        }
}

/** The page's header and body. */
@RunWith(AndroidJUnit4::class)
class ReaderTemplateTests {
    private val now = date(1_700_000_000)

    private fun html(article: Article, baseSize: Float = 16f, colors: CairnColors = LightColors) =
        ReaderTemplate.html(context.assets, article, baseSize, colors, now)

    @Test
    fun theBylineShowsThePublishedDateNotTheDateAdded() {
        val published = now - 10.days
        val article = storedArticle("a1").copy(addedAt = now, publishedDate = published)
        val byline = ReaderTemplate.byline(article, now)
        assertEquals("example.com | ${published.relativeDayLabel(now)}", byline)
        assertFalse("Today" in byline)
    }

    @Test
    fun theBylineOmitsAMissingDate() {
        val article = storedArticle("a1").copy(author = "Ada", readingTime = 5)
        assertEquals("Ada | 5 min read", ReaderTemplate.byline(article, now))
    }

    @Test
    fun anEmailWithoutAnAuthorIsFromEmail() {
        val article = storedArticle("a1").copy(url = "email://abc")
        assertEquals("Email", ReaderTemplate.byline(article, now))
    }

    @Test
    fun thePageHoldsTheEscapedHeaderAndTheBody() {
        val html = html(
            storedArticle("a1").copy(title = "<b>Fish</b> & {{body}}", content = "<p>Body</p>"), baseSize = 17f,
        )
        assertTrue("&lt;b&gt;Fish&lt;/b&gt; &amp; &#123;&#123;body}}" in html)
        assertTrue("<article>\n<p>Body</p>\n</article>" in html)
        assertTrue("--base-size: 17.0px" in html)
        assertTrue("<a href=\"https://example.com/a1\">" in html)
        assertFalse("{{" in html)
    }

    @Test
    fun thePageHasTheThemesColours() {
        val article = storedArticle("a1")
        assertTrue(":root { --base-size: 16.0px; --text: #17100DFF;" in html(article))
        assertTrue(":root { --base-size: 16.0px; --text: #EAE1DBFF;" in html(article, colors = DarkColors))
    }

    @Test
    fun withoutABodyThePageShowsTheDescription() {
        assertTrue("<p>Summary</p>" in html(storedArticle("a1").copy(description = "Summary")))
    }

    @Test
    fun theStylesheetAndFontsAreBundled() {
        for (name in listOf("reader.css", "AtkinsonHyperlegibleNext_400Regular.ttf", "Inter_700Bold.ttf")) {
            context.assets.open(name).close()
        }
    }

    @Test
    fun onlyWebMailAndPhoneLinksAreOffered() {
        for (url in listOf("https://example.com/a", "http://example.com", "mailto:a@b.com?subject=x", "tel:+4420")) {
            assertEquals(url, ReaderTemplate.linkURL(url).toString())
        }
        for (url in listOf(
            "intent://a#Intent;end", "file:///a", "content://a/b", "javascript:alert(1)", "data:text/html,a", "sms:1",
            "mailto:", "/a",
        )) {
            assertNull(url, ReaderTemplate.linkURL(url))
        }
    }

    @Test
    fun onlyWebLinksAreWebURLs() {
        assertEquals("https://example.com/a", ReaderTemplate.webURL("https://example.com/a").toString())
        for (url in listOf("email://abc", "javascript:alert(1)", "intent://a#Intent;end", "file:///a", "https:", "")) {
            assertNull(url, ReaderTemplate.webURL(url))
        }
    }
}
