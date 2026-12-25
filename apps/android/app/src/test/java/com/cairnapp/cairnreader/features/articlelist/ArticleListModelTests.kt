package com.cairnapp.cairnreader.features.articlelist

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.UserContentResponse
import com.cairnapp.cairnreader.services.HTTPClient
import com.cairnapp.cairnreader.services.Page
import com.cairnapp.cairnreader.services.ReadService
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.SyncFixtures
import com.cairnapp.cairnreader.support.eventually
import com.cairnapp.cairnreader.support.makeAuth
import com.cairnapp.cairnreader.support.query
import com.cairnapp.cairnreader.support.runOnMain
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private fun page(vararg ids: String, cursor: String? = null): Page<UserContentResponse> =
    HTTPClient.json.decodeFromString(SyncFixtures.readsPage(ids.toList(), hasMore = cursor != null, cursor = cursor))

/** A response the test answers later. */
private class Pending {
    private val answer = CompletableDeferred<Page<UserContentResponse>>()
    var isWaiting = false
        private set

    suspend fun wait(): Page<UserContentResponse> {
        isWaiting = true
        return answer.await()
    }

    fun resolve(page: Page<UserContentResponse>) = answer.complete(page)
}

/** The page and search requests a model makes, answered by [pages] and [results]. */
private class Source(private val scope: CoroutineScope) {
    val cursors = mutableListOf<String?>()
    val queries = mutableListOf<String>()
    var pages: suspend (String?) -> Page<UserContentResponse> = { page() }
    var results: suspend (String) -> Page<UserContentResponse> = { page() }

    private val fetchPage: suspend (String?) -> Page<UserContentResponse> = { cursor ->
        cursors += cursor
        pages(cursor)
    }

    fun model(paged: Boolean = true) = ArticleListModel(
        scope,
        fetchPage.takeIf { paged },
        search = { query ->
            queries += query
            results(query)
        },
        debounce = 20.milliseconds,
    )
}

private val ArticleListModel.ids: List<String> get() = articles.map { it.id }

@RunWith(AndroidJUnit4::class)
class ArticleListModelTests {
    @Test
    fun resetsThenAppendsAcrossPagesViaTheCursor() = runOnMain {
        val source = Source(this)
        source.pages = { cursor -> if (cursor == null) page("a", "b", cursor = "cursor-1") else page("c") }
        val model = source.model()
        assertTrue(model.isLoading)

        model.refresh()
        assertEquals(listOf("a", "b"), model.ids)
        assertFalse(model.isLoading)

        model.loadMore()
        assertEquals(listOf("a", "b", "c"), model.ids)
        assertEquals(listOf(null, "cursor-1"), source.cursors)
        assertFalse(model.hasMore)
    }

    /** A failed reset is `resetFailed` (the screen's banner or error state), a failed load-more a message. */
    @Test
    fun reportsAFailedResetAndAFailedLoadMore() = runOnMain {
        val source = Source(this)
        source.pages = { throw IOException("offline") }
        val model = source.model()

        model.refresh()
        assertTrue(model.resetFailed)
        assertFalse(model.isLoading)

        source.pages = { page("a", cursor = "c1") }
        model.refresh()
        assertFalse(model.resetFailed)

        source.pages = { throw IOException("offline") }
        model.loadMore()
        assertEquals("Failed to load articles. Please try again.", model.alertMessage)
        assertEquals(listOf("a"), model.ids)
    }

    @Test
    fun loadMoreIsANoOpWhileLoadingMoreOrAfterTheLastPage() = runOnMain {
        val source = Source(this)
        source.pages = { page("a", cursor = "c1") }
        val model = source.model()
        model.refresh()

        val pending = Pending()
        source.pages = { pending.wait() }
        val first = launch { model.loadMore() }
        eventually { pending.isWaiting }
        model.loadMore()
        assertEquals(listOf(null, "c1"), source.cursors)

        pending.resolve(page("b"))
        first.join()
        model.loadMore()
        assertEquals(listOf(null, "c1"), source.cursors)
        assertEquals(listOf("a", "b"), model.ids)
    }

    @Test
    fun liveSearchDebouncesTheQueryAndReplacesTheList() = runOnMain {
        val source = Source(this)
        source.results = { page("s1", "s2") }
        val model = source.model()
        model.refresh()

        model.query = "te"
        model.query = "term "

        assertEquals("term", model.searchQuery)
        eventually { model.ids == listOf("s1", "s2") }
        assertEquals(listOf("term"), source.queries)
        assertTrue(model.isShowingResults)
    }

    @Test
    fun scopesSearchToTheListItWasGiven() = runOnMain {
        val server = StubServer { StubServer.json(200, SyncFixtures.readsPage(listOf("s1"))) }
        val read = ReadService(makeAuth(server), AuthFixtures.user.id)
        val model = ArticleListModel(this, read, ContentList.FEED, fetchPage = null)

        model.query = "term"

        eventually { model.ids == listOf("s1") }
        val request = server.requests.first()
        assertEquals("/api/v1/content/user/user-1/search", request.url.encodedPath)
        assertEquals(mapOf("q" to "term", "list" to "feed", "limit" to "20"), request.query)
    }

    @Test
    fun leavesExcludedIDsOutOfPagesAndSearchResults() = runOnMain {
        val source = Source(this)
        source.pages = { page("a", "queued") }
        source.results = { page("s1", "queued") }
        val model = source.model()
        model.exclude = setOf("queued")

        model.refresh()
        assertEquals(listOf("a"), model.ids)

        model.query = "term"
        eventually { model.ids == listOf("s1") }

        // Applied when read: a row comes back once its id leaves the set.
        model.exclude = emptySet()
        assertEquals(listOf("s1", "queued"), model.ids)
    }

    @Test
    fun aRefreshDuringSearchRerunsTheSearch() = runOnMain {
        val source = Source(this)
        source.results = { page("s1") }
        val model = source.model()
        model.query = "term"
        eventually { model.ids == listOf("s1") }

        source.results = { page("s2") }
        model.refresh()

        assertEquals(listOf("s2"), model.ids)
        assertEquals(listOf("term", "term"), source.queries)
    }

    @Test
    fun clearingSearchRestoresTheListAtOnceThenRefreshesItWithoutASpinner() = runOnMain {
        val source = Source(this)
        source.pages = { page("a", "b", cursor = "c1") }
        val model = source.model()
        model.refresh()

        model.query = "nothing"
        eventually { model.isShowingResults }
        assertEquals(emptyList<String>(), model.ids)

        source.pages = { page("a", "b", "new", cursor = "c2") }
        model.query = ""

        assertNull(model.searchQuery)
        assertEquals(listOf("a", "b"), model.ids)
        assertFalse(model.isLoading)
        eventually { model.ids == listOf("a", "b", "new") }
        assertEquals(listOf(null, null), source.cursors)
    }

    @Test
    fun aListReloadDuringSearchUpdatesWhatSearchRestoresNotTheResults() = runOnMain {
        val source = Source(this)
        source.pages = { page("a") }
        source.results = { page("s1") }
        val model = source.model()
        model.refresh()

        // A reset that lands while results show.
        val pending = Pending()
        source.pages = { pending.wait() }
        val reload = launch { model.refresh() }
        eventually { pending.isWaiting }
        model.query = "term"
        eventually { model.ids == listOf("s1") }
        pending.resolve(page("a", "fresh"))
        reload.join()
        assertEquals(listOf("s1"), model.ids)

        source.pages = { awaitCancellation() }
        model.query = ""
        assertEquals(listOf("a", "fresh"), model.ids)
    }

    @Test
    fun dropsARefreshSearchResponseThatLandsAfterSearchCloses() = runOnMain {
        val source = Source(this)
        source.pages = { page("a", "b", cursor = "c1") }
        source.results = { page("s1") }
        val model = source.model()
        model.refresh()
        model.query = "term"
        eventually { model.ids == listOf("s1") }

        val pending = Pending()
        source.results = { pending.wait() }
        val refresh = launch { model.refresh() }
        eventually { pending.isWaiting }
        model.query = ""
        assertEquals(listOf("a", "b"), model.ids)

        pending.resolve(page("late"))
        refresh.join()
        assertEquals(listOf("a", "b"), model.ids)
        assertFalse(model.isShowingResults)
    }

    @Test
    fun aRefreshInsideTheDebounceStillRestoresTheList() = runOnMain {
        val source = Source(this)
        source.pages = { page("a", "b", cursor = "c1") }
        source.results = { page("s1") }
        val model = source.model()
        model.refresh()

        model.query = "term"
        model.refresh()
        assertEquals(listOf("s1"), model.ids)
        // Past the debounce.
        delay(50.milliseconds)

        source.pages = { awaitCancellation() }
        model.query = ""
        assertEquals(listOf("a", "b"), model.ids)
    }

    @Test
    fun holdsLoadMoreWhileTheQuietReloadAfterSearchIsInFlight() = runOnMain {
        val source = Source(this)
        source.pages = { page("a", "b", cursor = "c1") }
        source.results = { page("s1") }
        val model = source.model()
        model.refresh()
        model.query = "term"
        eventually { model.ids == listOf("s1") }

        val pending = Pending()
        source.pages = { pending.wait() }
        model.query = ""
        eventually { pending.isWaiting }

        assertFalse(model.canLoadMore)
        model.loadMore()
        assertEquals(listOf(null, null), source.cursors)

        pending.resolve(page("a", "b", "c", cursor = "c2"))
        eventually { model.ids == listOf("a", "b", "c") && model.canLoadMore }
        source.pages = { page() }
        model.loadMore()
        assertEquals(listOf(null, null, "c2"), source.cursors)
    }

    /** The earlier query's response does not replace the newer query's results. */
    @Test
    fun aSearchResponseForAnEarlierQueryIsDropped() = runOnMain {
        val source = Source(this)
        source.results = { page("s1") }
        val model = source.model()
        model.query = "old"
        eventually { model.ids == listOf("s1") }

        val pending = Pending()
        source.results = { pending.wait() }
        val refresh = launch { model.refresh() }
        eventually { pending.isWaiting }
        source.results = { page("new") }
        model.query = "new"
        eventually { model.ids == listOf("new") }

        pending.resolve(page("stale"))
        refresh.join()
        assertEquals(listOf("new"), model.ids)
    }

    @Test
    fun aFailedQuietReloadLeavesLoadMoreContinuingTheRestoredList() = runOnMain {
        val source = Source(this)
        source.pages = { page("a", "b", cursor = "c1") }
        source.results = { page("s1") }
        val model = source.model()
        model.refresh()
        model.query = "term"
        eventually { model.ids == listOf("s1") }

        source.pages = { throw IOException("offline") }
        model.query = ""
        eventually { model.resetFailed && model.canLoadMore }
        assertEquals(listOf("a", "b"), model.ids)

        source.pages = { page("c") }
        model.loadMore()
        assertEquals(listOf("a", "b", "c"), model.ids)
        assertEquals("c1", source.cursors.last())
    }

    @Test
    fun aSearchFailureIsAnAlertAndKeepsTheList() = runOnMain {
        val source = Source(this)
        source.pages = { page("a") }
        source.results = { throw IOException("offline") }
        val model = source.model()
        model.refresh()

        model.query = "term"

        eventually { model.alertMessage == "Failed to search articles. Please try again." }
        assertEquals(listOf("a"), model.ids)
    }

    @Test
    fun aSlowEarlierResetDoesNotOverwriteANewerOne() = runOnMain {
        val source = Source(this)
        val pending = Pending()
        source.pages = { pending.wait() }
        val model = source.model()
        val slow = launch { model.refresh() }
        eventually { pending.isWaiting }

        source.pages = { page("new") }
        model.refresh()
        pending.resolve(page("old"))
        slow.join()

        assertEquals(listOf("new"), model.ids)
    }

    @Test
    fun aResetDropsALoadMoreStillInFlight() = runOnMain {
        val source = Source(this)
        source.pages = { page("a", cursor = "c1") }
        val model = source.model()
        model.refresh()

        val pending = Pending()
        source.pages = { pending.wait() }
        val more = launch { model.loadMore() }
        eventually { pending.isWaiting }
        source.pages = { page("fresh") }
        model.refresh()
        pending.resolve(page("stale"))
        more.join()

        assertEquals(listOf("fresh"), model.ids)
    }

    @Test
    fun aSearchOnlyModelRestoresNothingAndFetchesNoPage() = runOnMain {
        val source = Source(this)
        source.results = { page("s1") }
        val model = source.model(paged = false)
        assertFalse(model.isLoading)

        model.query = "term"
        eventually { model.ids == listOf("s1") }
        model.query = ""

        assertEquals(emptyList<String>(), model.ids)
        assertFalse(model.isShowingResults)
        model.loadMore()
        assertEquals(emptyList<String?>(), source.cursors)
    }

    @Test
    fun articleAfterAnswersTheNextShownRow() = runOnMain {
        val source = Source(this)
        source.pages = { page("a", "b", "c") }
        val model = source.model()
        model.refresh()
        model.exclude = setOf("b")

        assertEquals("c", model.article(after = "a")?.id)
        assertNull(model.article(after = "c"))
        assertNull(model.article(after = "missing"))
    }
}
