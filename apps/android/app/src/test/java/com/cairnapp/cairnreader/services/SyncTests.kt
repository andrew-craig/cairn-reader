package com.cairnapp.cairnreader.services

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.NetworkError
import com.cairnapp.cairnreader.models.UpdateUserContentRequest
import com.cairnapp.cairnreader.store.Outbox
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.StubServer.Companion.json
import com.cairnapp.cairnreader.support.StubServer.Companion.offline
import com.cairnapp.cairnreader.support.SyncFixtures
import com.cairnapp.cairnreader.support.SyncHarness
import com.cairnapp.cairnreader.support.assertThrows
import com.cairnapp.cairnreader.support.query
import com.cairnapp.cairnreader.support.storedArticle
import java.util.concurrent.CountDownLatch
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Answers PATCHes with [patch], the Reads list with [page], and a detail with its body. */
private fun server(patch: StubServer.Reply = SyncFixtures.ok, page: String = SyncFixtures.readsPage(emptyList())) =
    StubServer { request ->
        val id = request.url.pathSegments.last()
        when {
            request.method == "PATCH" -> patch
            id == "user-1" -> json(200, page)
            else -> json(200, SyncFixtures.detail(id))
        }
    }

private val favoriteTrue = UpdateUserContentRequest(isFavorite = true)
private val FAVORITE = Outbox.Field.IS_FAVORITE
private val serverError = json(500, AuthFixtures.errorBody("Server error"))

private suspend fun SyncHarness.store(id: String) = session.articles.upsertMany(listOf(storedArticle(id)))
private suspend fun SyncHarness.body(id: String) = session.articles.getById(id)?.content

@RunWith(AndroidJUnit4::class)
class SyncRunTests {
    @Test
    fun runPrefetchesBodies() = runTest {
        val harness = SyncHarness(server())
        harness.store("a1")

        harness.sync.run()

        assertEquals(SyncFixtures.body("a1"), harness.body("a1"))
    }

    @Test
    fun runDrainsBeforePrefetching() = runTest {
        val harness = SyncHarness(server())
        harness.store("a1")
        harness.enqueue("a1", FAVORITE, favoriteTrue)

        harness.sync.run()

        assertEquals(listOf("PATCH a1", "GET a1"), harness.requests)
        assertEquals(0, harness.outboxCount())
    }

    /** A failed drain does not stop the prefetch (and `run` does not throw). */
    @Test
    fun aFailedDrainDoesNotStopThePrefetch() = runTest {
        val harness = SyncHarness(server(patch = serverError))
        harness.store("a1")
        harness.enqueue("a1", FAVORITE, favoriteTrue)

        harness.sync.run()

        assertEquals(listOf("PATCH a1", "GET a1"), harness.requests)
        assertEquals(1, harness.outboxCount())
        assertEquals(SyncFixtures.body("a1"), harness.body("a1"))
    }

    @Test
    fun aRunRequestedDuringARunJoinsIt() = runTest {
        val entered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val harness = SyncHarness(
            StubServer { request ->
                entered.countDown()
                gate.await()
                json(200, SyncFixtures.detail(request.url.pathSegments.last()))
            },
        )
        harness.store("a1")

        // Undispatched, so each has asked for its run before the next line.
        val first = launch(start = CoroutineStart.UNDISPATCHED) { harness.sync.run() }
        entered.await()
        val second = launch(start = CoroutineStart.UNDISPATCHED) { harness.sync.run() }
        gate.countDown()
        first.join()
        second.join()

        assertEquals(listOf("GET a1"), harness.requests)
    }

    @Test
    fun aNewRunStartsOnceThePreviousFinished() = runTest {
        val harness = SyncHarness(server(patch = serverError), online = false)
        harness.enqueue("a1", FAVORITE, favoriteTrue)

        harness.sync.run()
        harness.sync.run()

        assertEquals(listOf("PATCH a1", "PATCH a1"), harness.requests)
    }
}

@RunWith(AndroidJUnit4::class)
class SyncReadsTests {
    @Test
    fun aFirstPageSyncDrainsFetchesWritesAndPrefetchesInThatOrder() = runTest {
        val harness = SyncHarness(server(page = SyncFixtures.readsPage(listOf("a1", "a2"))))
        harness.enqueue("a0", FAVORITE, favoriteTrue)

        val next = harness.sync.syncReads(after = null)

        assertNull(next)
        assertEquals(listOf("PATCH a0", "GET user-1"), harness.requests.take(2))
        assertEquals(setOf("GET a1", "GET a2"), harness.requests.drop(2).toSet())
        assertEquals(SyncFixtures.body("a2"), harness.body("a2"))
    }

    @Test
    fun aLaterPageUsesTheCursorWithoutDrainingOrPrefetching() = runTest {
        val harness = SyncHarness(server(page = SyncFixtures.readsPage(listOf("a3"), hasMore = true, cursor = "c2")))
        harness.enqueue("a0", FAVORITE, favoriteTrue)
        val previous = ReadsCursor("c1", last = Instant.fromEpochSeconds(2_000_000_000))

        val next = harness.sync.syncReads(after = previous)

        assertEquals(listOf("GET user-1"), harness.requests)
        assertEquals(mapOf("list" to "reads", "limit" to "20", "cursor" to "c1"), harness.server.requests[0].query)
        assertEquals(ReadsCursor("c2", last = Instant.parse("2025-01-15T10:00:59Z")), next)
        assertNotNull(harness.session.articles.getById("a3"))
        assertEquals(1, harness.outboxCount())
    }

    @Test
    fun aFailedFetchThrows() = runTest {
        val harness = SyncHarness(StubServer(), online = false)

        assertThrows<NetworkError> { harness.sync.syncReads(after = null) }
    }

    /**
     * A Save to Reads made while a page is in flight: the page does not have the article yet. Its
     * drain runs after the page's `syncPage`, which keeps the article for its outbox row; a drain in
     * between would remove the row and let the page delete the article.
     */
    @Test
    fun aDrainRequestedDuringAPageFetchRunsAfterThatPagesWrite() = runTest {
        lateinit var harness: SyncHarness
        harness = SyncHarness(
            StubServer { request ->
                when {
                    request.method == "PATCH" -> SyncFixtures.ok
                    request.url.pathSegments.last() == "user-1" -> {
                        runBlocking {
                            harness.session.mutations.saveToReads(storedArticle("saved").copy(list = ContentList.FEED))
                        }
                        json(200, SyncFixtures.readsPage(listOf("a1")))
                    }
                    else -> offline
                }
            },
            online = false,
        )

        harness.sync.syncReads(after = null)
        harness.sync.drain()

        assertEquals(listOf("GET user-1", "PATCH saved"), harness.requests)
        assertNotNull(harness.session.articles.getById("saved"))
        assertEquals(0, harness.outboxCount())
    }

    @Test
    fun aDroppedRowIsFollowedByAFirstPageSync() = runTest {
        val harness = SyncHarness(
            server(json(422, AuthFixtures.errorBody("nope")), SyncFixtures.readsPage(listOf("a1"))), online = false,
        )
        harness.store("a1")

        harness.session.mutations.setFavorite("a1", isFavorite = true)
        harness.sync.drain()

        assertEquals(listOf("PATCH a1", "GET user-1"), harness.requests)
        assertFalse(harness.session.articles.getById("a1")!!.isFavorite)
    }

    @Test
    fun requestsAfterStopDoNothing() = runTest {
        val harness = SyncHarness(server())
        harness.store("a1")
        harness.enqueue("a1", FAVORITE, favoriteTrue)
        harness.sync.stop()

        harness.sync.requestDrain()
        harness.sync.drain()
        harness.sync.run()
        assertThrows<CancellationException> { harness.sync.syncReads(after = null) }

        assertTrue(harness.requests.isEmpty())
    }
}
