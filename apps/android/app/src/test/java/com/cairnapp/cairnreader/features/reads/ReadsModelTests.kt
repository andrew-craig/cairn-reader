package com.cairnapp.cairnreader.features.reads

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.SyncFixtures
import com.cairnapp.cairnreader.support.SyncHarness
import com.cairnapp.cairnreader.support.date
import com.cairnapp.cairnreader.support.eventually
import com.cairnapp.cairnreader.support.query
import com.cairnapp.cairnreader.support.runOnMain
import com.cairnapp.cairnreader.support.storedArticle
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A server for one user's Reads: list pages by cursor, search results, PATCHes and details, all
 * failing as unreachable while offline.
 */
private class ReadsServer {
    @Volatile var online = true

    /** Page JSON by cursor; "" is the first page. */
    val pages = ConcurrentHashMap<String, String>()
    @Volatile var results = SyncFixtures.readsPage(emptyList())

    val stub = StubServer { request ->
        val id = request.url.pathSegments.last()
        when {
            !online -> StubServer.offline
            request.method == "PATCH" -> SyncFixtures.ok
            id == "user-1" ->
                StubServer.json(200, pages[request.query["cursor"] ?: ""] ?: SyncFixtures.readsPage(emptyList()))
            id == "search" -> StubServer.json(200, results)
            else -> StubServer.json(200, SyncFixtures.detail(id))
        }
    }
}

@RunWith(AndroidJUnit4::class)
class ReadsModelTests {
    private val server = ReadsServer()
    private val harness = SyncHarness(server.stub)
    private val store = harness.session.articles
    private var now = date(1_700_000_000)
    private val model by lazy { ReadsModel(harness.session) { now } }

    private val ids get() = model.articles.map { it.id }
    private val listRequests get() = harness.requests.count { it == "GET user-1" }

    /** Runs the model's store observation as `ReadsScreen` does: restarted whenever the window changes. */
    private fun CoroutineScope.follow() = launch {
        while (true) {
            val window = model.window
            val observing = launch { model.observe(window) }
            while (model.window == window) delay(5.milliseconds)
            observing.cancel()
        }
    }

    /** The newest 100 stored rows show before (and without) a sync. */
    @Test
    fun storedRowsShowBeforeTheFirstSync() = runOnMain {
        store.upsertMany((0..100).map { storedArticle("a$it").copy(addedAt = date(1000 + it)) })
        assertTrue(model.isLoading)

        follow()

        eventually { ids.size == ReadsModel.STORED_LIMIT }
        assertEquals("a100", ids.first())
        assertFalse("a0" in ids)
        assertFalse(model.isLoading)
        assertEquals(emptyList<String>(), harness.requests)
    }

    @Test
    fun aFailedSyncKeepsTheRowsAndShowsTheCachedBanner() = runOnMain {
        store.upsertMany(listOf(storedArticle("a1")))
        server.online = false
        follow()
        eventually { ids == listOf("a1") }

        model.appear()

        assertEquals(listOf("a1"), ids)
        assertEquals("Showing cached data — pull to refresh", model.notice)
        assertFalse(model.showsError)
    }

    @Test
    fun aFailedSyncWithNoRowsIsTheErrorState() = runOnMain {
        server.online = false
        follow()

        model.appear()
        eventually { !model.isLoading }

        assertTrue(model.showsError)
        assertNull(model.notice)

        // Retry.
        server.online = true
        server.pages[""] = SyncFixtures.readsPage(listOf("a1"))
        model.refresh()
        eventually { ids == listOf("a1") }
        assertFalse(model.showsError)
    }

    /**
     * A queued save is listed with the pending note, and keeps its row but loses the note once the
     * outbox drains.
     */
    @Test
    fun thePendingNoteFollowsTheOutbox() = runOnMain {
        server.online = false
        follow()

        harness.session.mutations.saveToReads(storedArticle("queued").copy(list = ContentList.FEED))

        eventually { model.pendingIDs == setOf("queued") }
        assertEquals(listOf("queued"), ids)

        server.online = true
        harness.sync.drain()

        eventually { model.pendingIDs.isEmpty() }
        assertEquals(listOf("queued"), ids)
    }

    @Test
    fun anArticleArchivedElsewhereDisappearsAfterASync() = runOnMain {
        server.pages[""] = SyncFixtures.readsPage(listOf("a1", "a2"))
        follow()
        model.appear()
        eventually { ids == listOf("a1", "a2") }

        server.pages[""] = SyncFixtures.readsPage(listOf("a1"))
        model.refresh()

        eventually { ids == listOf("a1") }
    }

    @Test
    fun theWindowGrowsWithPaging() = runOnMain {
        val first = (0..<20).map { "p$it" }
        server.pages[""] = SyncFixtures.readsPage(first, hasMore = true, cursor = "c1")
        server.pages["c1"] = SyncFixtures.readsPage(listOf("p20"), skip = 20)
        // Older than every page: shown until the first sync narrows the window.
        store.upsertMany(listOf(storedArticle("old")))
        follow()
        eventually { ids == listOf("old") }

        model.appear()
        assertNotNull((model.window as ReadsModel.Window.AddedSince).date)
        eventually { ids == first }

        model.loadMore()
        assertEquals(ReadsModel.Window.AddedSince(null), model.window)
        eventually { ids == first + "p20" }
        assertEquals(2, listRequests)

        // After the last page there is nothing more to load.
        assertFalse(model.canLoadMore)
        model.loadMore()
        assertEquals(2, listRequests)
    }

    @Test
    fun loadMoreDoesNothingBeforeTheFirstSync() = runOnMain {
        model.loadMore()
        assertEquals(emptyList<String>(), harness.requests)
    }

    @Test
    fun appearingSyncsAgainOnlyAfterTheTTL() = runOnMain {
        model.appear()
        model.appear()
        assertEquals(1, listRequests)

        now += ReadsModel.REFETCH_INTERVAL + 1.seconds
        model.appear()
        assertEquals(2, listRequests)
    }

    @Test
    fun archivingRemovesTheRowThroughTheOutbox() = runOnMain {
        server.pages[""] = SyncFixtures.readsPage(listOf("a1", "a2"))
        follow()
        model.appear()
        eventually { ids == listOf("a1", "a2") }

        model.archive(model.articles.first())

        eventually { ids == listOf("a2") }
        eventually { "PATCH a1" in harness.requests }
    }

    @Test
    fun archivingASearchResultTakesItOutOfTheResults() = runOnMain {
        store.upsertMany(listOf(storedArticle("a1"), storedArticle("a2")))
        server.results = SyncFixtures.readsPage(listOf("a1", "a2"))
        follow()

        model.search.query = "term"
        eventually { model.search.isShowingResults && ids == listOf("a1", "a2") }

        model.archive(model.articles.first())

        assertEquals(listOf("a2"), ids)
        eventually { "PATCH a1" in harness.requests }
    }

    @Test
    fun searchResultsReplaceTheStoredRowsWhileAQueryIsHeld() = runOnMain {
        store.upsertMany(listOf(storedArticle("a1")))
        server.results = SyncFixtures.readsPage(listOf("s1"))
        follow()
        eventually { ids == listOf("a1") }

        model.search.query = "term"
        eventually { ids == listOf("s1") }
        assertEquals("reads", server.stub.requests.last().query["list"])

        model.search.query = ""
        assertEquals(listOf("a1"), ids)
    }

    @Test
    fun articleAfterAnswersTheNextRow() = runOnMain {
        store.upsertMany(
            listOf(storedArticle("a1").copy(addedAt = date(2)), storedArticle("a2").copy(addedAt = date(1))),
        )
        follow()
        eventually { ids == listOf("a1", "a2") }

        assertEquals("a2", model.article(after = "a1")?.id)
        assertNull(model.article(after = "a2"))
    }
}
