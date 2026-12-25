package com.cairnapp.cairnreader.features.feed

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.SyncFixtures
import com.cairnapp.cairnreader.support.SyncHarness
import com.cairnapp.cairnreader.support.date
import com.cairnapp.cairnreader.support.eventually
import com.cairnapp.cairnreader.support.query
import com.cairnapp.cairnreader.support.runOnMain
import com.cairnapp.cairnreader.support.storedArticle
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private fun feedPage(vararg ids: String) = SyncFixtures.readsPage(ids.toList(), list = ContentList.FEED)

/**
 * A server for one user's Feed: `list=feed` pages, an empty Reads page for the sync after a dropped
 * outbox row, search results and PATCHes, all failing as unreachable while offline.
 */
private class FeedServer {
    @Volatile var online = true
    @Volatile var feed = feedPage()
    @Volatile var results = feedPage()
    @Volatile var patch = SyncFixtures.ok

    val stub = StubServer { request ->
        when {
            !online -> StubServer.offline
            request.method == "PATCH" -> patch
            request.url.pathSegments.last() == "search" -> StubServer.json(200, results)
            else -> StubServer.json(200, if (request.isFeed) feed else SyncFixtures.readsPage(emptyList()))
        }
    }
}

private val Request.isFeed: Boolean get() = query["list"] == "feed"

/** A saved row is hidden by the store's ids. */
@RunWith(AndroidJUnit4::class)
class FeedModelTests {
    private val server = FeedServer()
    private val harness = SyncHarness(server.stub)
    private var now = date(1_700_000_000)
    private val model by lazy { FeedModel(harness.session) { now } }

    private val ids get() = model.list.articles.map { it.id }
    private val feedRequests get() = server.stub.requests.count { it.isFeed }
    private suspend fun cachedIDs() = harness.session.feedCache.load().map { it.id }

    /** Runs the stored-id observation, as `FeedScreen` does. */
    private fun CoroutineScope.observing() = launch { model.observeSaved() }

    @Test
    fun fetchesOnlyTheFeedListAndNeverStoresIt() = runOnMain {
        server.feed = feedPage("a", "b")

        model.appear()

        assertEquals(listOf("a", "b"), ids)
        assertEquals(1, feedRequests)
        assertEquals(listOf("GET user-1"), harness.requests)
        assertNull(harness.session.articles.getById("a"))
    }

    @Test
    fun cachesTheFetchedPage() = runOnMain {
        server.feed = feedPage("a")

        model.appear()

        assertEquals(listOf("a"), cachedIDs())
        assertNull(model.notice)
    }

    @Test
    fun showsTheCachedPageWithAStaleBannerWhenTheRefreshFails() = runOnMain {
        harness.session.feedCache.save(listOf(storedArticle("old").copy(list = ContentList.FEED)))
        server.online = false

        model.appear()

        assertEquals(listOf("old"), ids)
        assertEquals("Showing cached data — pull to refresh", model.notice)
        assertFalse(model.showsError)
    }

    @Test
    fun showsTheErrorStateWithRetryWhenNothingIsCached() = runOnMain {
        server.online = false

        model.appear()

        assertTrue(model.showsError)
        assertNull(model.notice)

        // Retry.
        server.online = true
        server.feed = feedPage("a")
        model.list.refresh()
        assertEquals(listOf("a"), ids)
        assertFalse(model.showsError)
    }

    @Test
    fun anEmptyFeedIsNeitherLoadingNorAnError() = runOnMain {
        model.appear()

        assertEquals(emptyList<String>(), ids)
        assertFalse(model.list.isLoading)
        assertFalse(model.showsError)
    }

    /** The row leaves the Feed and its cache. */
    @Test
    fun anOfflineSaveHidesTheRowAndQueuesIt() = runOnMain {
        server.feed = feedPage("a", "b")
        observing()
        model.appear()
        server.online = false

        model.saveToReads(model.list.articles.first())

        eventually { ids == listOf("b") }
        eventually { cachedIDs() == listOf("b") }
        assertEquals(1, harness.outboxCount())
        assertEquals(ContentList.READS, harness.session.articles.getById("a")?.list)
    }

    /** The drain drops the `list` row and deletes the store row, so the row is listed again. */
    @Test
    fun aRejectedSaveShowsTheRowAgain() = runOnMain {
        server.feed = feedPage("a", "b")
        server.patch = StubServer.json(404, AuthFixtures.errorBody("gone"))
        observing()
        model.appear()

        model.saveToReads(model.list.articles.first())
        harness.sync.drain()

        assertEquals(0, harness.outboxCount())
        assertNull(harness.session.articles.getById("a"))
        eventually { ids == listOf("a", "b") }
    }

    /** Every stored id is left out of the pages, the cached page and the search results. */
    @Test
    fun storedIDsAreLeftOutOfPagesAndSearch() = runOnMain {
        harness.session.articles.upsertMany(listOf(storedArticle("a")))
        server.feed = feedPage("a", "b")
        server.results = feedPage("a", "c")
        observing()
        eventually { model.list.exclude == setOf("a") }

        model.appear()
        assertEquals(listOf("b"), ids)
        assertEquals(listOf("b"), cachedIDs())

        model.list.query = "term"
        eventually { ids == listOf("c") }
    }

    @Test
    fun savingDuringSearchLeavesTheCachedPage() = runOnMain {
        server.feed = feedPage("a", "b")
        server.results = feedPage("b")
        observing()
        model.appear()
        assertEquals(listOf("a", "b"), cachedIDs())

        model.list.query = "b"
        eventually { ids == listOf("b") }
        model.saveToReads(model.list.articles.first())

        eventually { ids.isEmpty() }
        assertEquals(listOf("a", "b"), cachedIDs())
    }

    /** The quiet refresh after a search is cleared caches its page too (`onReset`). */
    @Test
    fun clearingASearchRecachesTheRefreshedPage() = runOnMain {
        server.feed = feedPage("a")
        server.results = feedPage("s")
        model.appear()
        model.list.query = "s"
        eventually { ids == listOf("s") }

        server.feed = feedPage("c")
        model.list.query = ""

        eventually { cachedIDs() == listOf("c") }
        assertEquals(listOf("c"), ids)
    }

    @Test
    fun appearingRefreshesAgainOnlyAfterTheTTL() = runOnMain {
        model.appear()
        model.appear()
        assertEquals(1, feedRequests)

        now += FeedModel.REFETCH_INTERVAL + 1.seconds
        model.appear()
        assertEquals(2, feedRequests)
    }

    @Test
    fun articleAfterAnswersTheNextRow() = runOnMain {
        server.feed = feedPage("a", "b")
        model.appear()

        assertEquals("b", model.article(after = "a")?.id)
        assertNull(model.article(after = "b"))
    }
}
