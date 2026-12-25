package com.cairnapp.cairnreader.features.bookmarks

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.SyncFixtures
import com.cairnapp.cairnreader.support.SyncHarness
import com.cairnapp.cairnreader.support.eventually
import com.cairnapp.cairnreader.support.query
import com.cairnapp.cairnreader.support.runOnMain
import com.cairnapp.cairnreader.support.storedArticle
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A server for one user's favourites; a request waits until [held] is counted down. */
private class BookmarksServer {
    @Volatile var online = true
    @Volatile var held = CountDownLatch(0)
    @Volatile var page = SyncFixtures.readsPage(emptyList())

    val stub = StubServer {
        held.await()
        if (online) StubServer.json(200, page) else StubServer.offline
    }
}

private fun favorite(id: String) = storedArticle(id).copy(isFavorite = true)

@RunWith(AndroidJUnit4::class)
class BookmarksModelTests {
    private val server = BookmarksServer()
    private val harness = SyncHarness(server.stub)
    private val model by lazy { BookmarksModel(harness.session) }
    private val ids get() = model.list.articles.map { it.id }

    @Test
    fun rendersStoredFavoritesWhileTheNetworkCallIsPending() = runOnMain {
        harness.session.articles.upsertMany(listOf(favorite("fav-1"), storedArticle("plain")))
        server.held = CountDownLatch(1)

        val appearing = launch { model.appear() }
        eventually { ids == listOf("fav-1") }
        assertFalse(model.list.isLoading)

        server.held.countDown()
        appearing.join()
    }

    @Test
    fun doesNotBlankTheListWhenTheNetworkRefreshFails() = runOnMain {
        harness.session.articles.upsertMany(listOf(favorite("fav-1")))
        server.online = false

        model.appear()

        assertTrue(model.list.resetFailed)
        assertFalse(model.showsError)
        assertEquals(listOf("fav-1"), ids)
    }

    @Test
    fun showsTheErrorStateWhenTheRefreshFailsWithNothingStored() = runOnMain {
        server.online = false

        model.appear()

        assertTrue(model.showsError)
    }

    /** Bookmarks lists favourites from every list and never writes the store. */
    @Test
    fun listsFavoritesFromEveryListWithoutStoringThem() = runOnMain {
        server.page = SyncFixtures.readsPage(listOf("feed-1", "feed-2"), isFavorite = true, list = ContentList.FEED)

        model.appear()

        assertEquals(listOf("feed-1", "feed-2"), ids)
        val query = server.stub.requests.last().query
        assertEquals("true", query["is_favorite"])
        assertFalse("list" in query)
        assertTrue(harness.session.articles.listFavorites().isEmpty())
        assertNull(harness.session.articles.getById("feed-1"))
    }

    @Test
    fun searchesEveryList() = runOnMain {
        server.page = SyncFixtures.readsPage(listOf("s1"))

        model.list.query = "term"

        eventually { ids == listOf("s1") }
        val request = server.stub.requests.last()
        assertEquals("search", request.url.pathSegments.last())
        assertFalse("list" in request.query)
    }

    @Test
    fun refreshesOnEveryAppearance() = runOnMain {
        model.appear()
        model.appear()

        assertEquals(listOf("GET user-1", "GET user-1"), harness.requests)
    }
}
