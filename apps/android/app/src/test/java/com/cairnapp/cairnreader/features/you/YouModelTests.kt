package com.cairnapp.cairnreader.features.you

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.services.ReadService
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.Fixtures
import com.cairnapp.cairnreader.support.MainDispatcherRule
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.SyncFixtures
import com.cairnapp.cairnreader.support.SyncHarness
import com.cairnapp.cairnreader.support.date
import com.cairnapp.cairnreader.support.eventually
import com.cairnapp.cairnreader.support.jsonBody
import com.cairnapp.cairnreader.support.makeAuth
import com.cairnapp.cairnreader.support.query
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private class TestClock {
    var now: Instant = date(1_700_000_000)
}

private val countOK = StubServer.json(200, """{ "data": { "count": 5 } }""")
private val subscriptionsOK = StubServer.json(200, Fixtures.subscriptions)
private val notFound = StubServer.json(404, AuthFixtures.errorBody("not found"))

@RunWith(AndroidJUnit4::class)
class YouModelTests {
    @get:Rule
    val main = MainDispatcherRule()

    /** Answers by endpoint, since the two requests run concurrently and arrive in either order. */
    private fun makeServer(subscriptions: StubServer.Reply, count: StubServer.Reply) =
        StubServer { if (it.url.encodedPath.endsWith("/count")) count else subscriptions }

    private fun makeModel(server: StubServer, clock: TestClock = TestClock()) =
        YouModel(ReadService(makeAuth(server), AuthFixtures.user.id)) { clock.now }

    @Test
    fun loadsAllCounts() = runTest {
        val server = makeServer(subscriptionsOK, countOK)
        val model = makeModel(server)

        model.refreshIfStale()

        assertEquals(1, model.rssCount)
        assertEquals(1, model.newslettersCount)
        assertEquals(5, model.bookmarksCount)
        assertNull(model.errorMessage)
        assertEquals(
            setOf("/api/v1/content/user/user-1/subscriptions", "/api/v1/content/user/user-1/count"),
            server.paths.toSet(),
        )
        assertEquals("true", server.requests.first { it.url.encodedPath.endsWith("/count") }.query["is_favorite"])
    }

    @Test
    fun countsSocialAccountsApartFromRSS() = runTest {
        val subscriptions = StubServer.json(
            200,
            """
            { "data": { "subscriptions": [
              { "id": "sub-1", "type": "rss", "title": "Blog", "subscribed_at": "", "list": "reads",
                "rss_data": { "feed_id": "feed-1", "feed_url": "https://example.com/feed.xml" } },
              { "id": "sub-2", "type": "rss", "title": "Alice", "subscribed_at": "", "list": "feed",
                "rss_data": { "feed_id": "feed-2", "feed_url": "https://mastodon.social/@alice.rss",
                              "social": { "platform": "mastodon", "handle": "@alice@mastodon.social" } } }
            ], "total_count": 2, "failed_sources": [] } }
            """,
        )
        val model = makeModel(makeServer(subscriptions, countOK))

        model.refreshIfStale()

        assertEquals(1, model.rssCount)
        assertEquals(1, model.socialCount)
        assertEquals(0, model.newslettersCount)
    }

    @Test
    fun subscriptionsFailureStillShowsBookmarks() = runTest {
        val model = makeModel(makeServer(notFound, countOK))
        model.refreshIfStale()
        assertEquals(5, model.bookmarksCount)
        assertNull(model.rssCount)
        assertNull(model.newslettersCount)
        assertEquals("Failed to load subscription data", model.errorMessage)
    }

    @Test
    fun bookmarksFailureStillShowsSubscriptions() = runTest {
        val model = makeModel(makeServer(subscriptionsOK, notFound))
        model.refreshIfStale()
        assertEquals(1, model.rssCount)
        assertEquals(1, model.newslettersCount)
        assertNull(model.bookmarksCount)
        assertEquals("Failed to load bookmark data", model.errorMessage)
    }

    @Test
    fun bothFailingShowsTheSubscriptionsError() = runTest {
        val model = makeModel(makeServer(notFound, notFound))
        model.refreshIfStale()
        assertEquals("Failed to load subscription data", model.errorMessage)
    }

    @Test
    fun ttlPreventsRefetch() = runTest {
        val server = makeServer(subscriptionsOK, countOK)
        val clock = TestClock()
        val model = makeModel(server, clock)

        model.refreshIfStale()
        assertEquals(2, server.requests.size)

        clock.now += YouModel.REFETCH_INTERVAL
        model.refreshIfStale()
        assertEquals(2, server.requests.size)

        clock.now += 1.seconds
        model.refreshIfStale()
        assertEquals(4, server.requests.size)
    }

    /** Only a fully successful fetch starts the clock, so a partial failure is retried at once. */
    @Test
    fun partialFailureDoesNotStartTheClock() = runTest {
        val server = makeServer(subscriptionsOK, notFound)
        val model = makeModel(server)

        model.refreshIfStale()
        model.refreshIfStale()

        assertEquals(4, server.requests.size)
        assertEquals(1, model.rssCount)
    }
}

/**
 * The Bookmarks count after a favourite edit, through the session's outbox and `Sync`: the edit is only
 * queued, so the count can change once the drain has sent it.
 */
@RunWith(AndroidJUnit4::class)
class YouModelFavoriteTests {
    @get:Rule
    val main = MainDispatcherRule()

    private val online = AtomicBoolean(true)

    /** The server's bookmarks count, which each accepted favourite PATCH raises by one. */
    private val count = AtomicInteger(5)
    private val harness = SyncHarness(
        StubServer { request ->
            when {
                !online.get() -> StubServer.offline
                request.method == "PATCH" -> {
                    if (request.jsonBody["is_favorite"] == JsonPrimitive(true)) count.incrementAndGet()
                    SyncFixtures.ok
                }
                request.url.encodedPath.endsWith("/count") ->
                    StubServer.json(200, """{ "data": { "count": ${count.get()} } }""")
                else -> subscriptionsOK
            }
        },
    )
    private val clock = TestClock()
    private val model = YouModel(harness.session.read) { clock.now }

    /** Follows the outbox's favourite changes as `MainTabsModel` does. */
    private fun CoroutineScope.followingFavoriteChanges(): Job =
        launch { model.followFavoriteChanges(harness.session.outbox.favoriteChanges) }

    /**
     * Stops `Sync`, which ends `favoriteChanges`, and waits until [following] has taken every change the
     * drains announced.
     */
    private suspend fun settle(following: Job) {
        harness.sync.stop()
        following.join()
    }

    @Test
    fun favoriteSentByTheDrainIsCountedWhenYouAppearsWithinTheInterval() = runTest {
        val following = followingFavoriteChanges()
        model.refreshIfStale()
        assertEquals(5, model.bookmarksCount)

        harness.session.mutations.setFavorite("a1", isFavorite = true)
        harness.sync.drain()
        assertTrue("PATCH a1" in harness.requests)
        settle(following)

        clock.now += 1.seconds
        model.refreshIfStale()
        assertEquals(6, model.bookmarksCount)
    }

    @Test
    fun favoriteMadeOfflineIsCountedOnceSentAfterComingBackOnline() = runTest {
        val following = followingFavoriteChanges()
        model.refreshIfStale()

        online.set(false)
        harness.session.mutations.setFavorite("a1", isFavorite = true)
        harness.sync.drain()
        clock.now += 1.seconds
        model.refreshIfStale()
        // Not adjusted on the device: the server has not seen the edit.
        assertEquals(5, model.bookmarksCount)
        assertEquals(1, harness.outboxCount())

        online.set(true)
        harness.sync.run()
        assertEquals(0, harness.outboxCount())
        settle(following)

        clock.now += 1.seconds
        model.refreshIfStale()
        assertEquals(6, model.bookmarksCount)
    }

    @Test
    fun favoriteSentWhileYouIsVisibleRefetchesAtOnce() = runTest {
        val following = followingFavoriteChanges()
        model.refreshIfStale()
        model.isVisible = true

        harness.session.mutations.setFavorite("a1", isFavorite = true)
        harness.sync.drain()

        eventually { model.bookmarksCount == 6 }
        following.cancel()
    }

    @Test
    fun otherEditsDoNotMakeTheCountsStale() = runTest {
        val following = followingFavoriteChanges()
        model.refreshIfStale()

        harness.session.mutations.saveScrollPosition("a1", 0.5)
        harness.sync.drain()
        settle(following)

        assertTrue("PATCH a1" in harness.requests)
        count.set(6)

        clock.now += 1.seconds
        model.refreshIfStale()
        assertEquals(5, model.bookmarksCount)
    }
}
