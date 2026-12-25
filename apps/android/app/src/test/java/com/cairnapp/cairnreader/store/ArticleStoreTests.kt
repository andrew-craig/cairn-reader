package com.cairnapp.cairnreader.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.support.date
import com.cairnapp.cairnreader.support.inMemoryDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private fun makeArticle(
    id: String = "a1", title: String = "Article One", isRead: Boolean = false, isFavorite: Boolean = false,
    addedAt: Int = 1000, contentHash: String? = null,
) = Article(
    id = id, url = "https://example.com/$id", title = title, contentHash = contentHash, isRead = isRead,
    isFavorite = isFavorite, list = ContentList.READS, addedAt = date(addedAt),
)

@RunWith(AndroidJUnit4::class)
class ArticleStoreTests {
    private val database = inMemoryDatabase()
    private val store = ArticleStore(database)

    private suspend fun enqueue(articleID: String, field: Outbox.Field, payload: String) =
        database.write { it.outbox().upsert(articleID, field, payload, createdAt = 0) }

    /** Every stored id, newest first (rows added at the same time in no particular order). */
    private suspend fun storedIDs(): List<String> = store.observeReads().first().map { it.id }

    /** Follows [flow] for the test; `receive` waits for the next value. */
    private fun <Value> TestScope.follow(flow: Flow<Value>) = flow.produceIn(backgroundScope)

    // region upsertMany

    @Test
    fun insertsNewArticles() = runTest {
        store.upsertMany(listOf(makeArticle("a1"), makeArticle("a2")))

        assertEquals(2, storedIDs().size)
    }

    @Test
    fun updatesAnExistingRowInsteadOfDuplicatingIt() = runTest {
        store.upsertMany(listOf(makeArticle("a1", title = "Old Title")))
        store.upsertMany(listOf(makeArticle("a1", title = "New Title")))

        assertEquals(listOf("a1"), storedIDs())
        assertEquals("New Title", store.getById("a1")?.title)
    }

    @Test
    fun doesNotDeleteRowsAbsentFromTheIncomingPage() = runTest {
        store.upsertMany(listOf(makeArticle("a1")))
        store.upsertMany(listOf(makeArticle("a2")))

        assertEquals(setOf("a1", "a2"), storedIDs().toSet())
    }

    @Test
    fun roundTripsEveryField() = runTest {
        val article = makeArticle("a1", isRead = true, isFavorite = true, contentHash = "h1").copy(
            description = "Description", content = "<p>Body</p>", imageUrl = "https://example.com/image.jpg",
            author = "Author", publishedDate = date(-500.5), readingTime = 7, readAt = date(2000.25),
            scrollPosition = 0.42,
        )

        store.upsertMany(listOf(article))

        assertEquals(article, store.getById("a1"))
    }

    // endregion
    // region body round-tripping

    @Test
    fun contentIsNilWhenNoBodyHasBeenSaved() = runTest {
        store.upsertMany(listOf(makeArticle("a1")))

        assertNull(store.getById("a1")!!.content)
    }

    @Test
    fun roundTripsASavedBodyThroughGetById() = runTest {
        store.upsertMany(listOf(makeArticle("a1")))
        store.saveBody("a1", "<p>Hello</p>", contentHash = null)

        assertEquals("<p>Hello</p>", store.getById("a1")?.content)
    }

    /** Android only: the system SQLite's cursors stop at 2 MB a row. */
    @Test
    fun roundTripsALargeBody() = runTest {
        val body = "x".repeat(5_000_000)
        store.upsertMany(listOf(makeArticle("a1")))
        store.saveBody("a1", body, contentHash = null)

        assertEquals(body, store.getById("a1")?.content)
    }

    @Test
    fun preservesAnExistingBodyWhenALaterListSyncHasNoContent() = runTest {
        store.upsertMany(listOf(makeArticle("a1")))
        store.saveBody("a1", "<p>Hello</p>", contentHash = null)

        // A list-page refresh never carries the body.
        store.upsertMany(listOf(makeArticle("a1", title = "Refreshed")))

        val stored = store.getById("a1")
        assertEquals("Refreshed", stored?.title)
        assertEquals("<p>Hello</p>", stored?.content)
    }

    // endregion
    // region content_hash body invalidation

    @Test
    fun keepsTheBodyWhenARefreshedRowCarriesTheSameContentHash() = runTest {
        store.upsertMany(listOf(makeArticle("a1", contentHash = "h1")))
        store.saveBody("a1", "<p>Hello</p>", contentHash = "h1")

        store.upsertMany(listOf(makeArticle("a1", title = "Refreshed", contentHash = "h1")))

        val stored = store.getById("a1")
        assertEquals("Refreshed", stored?.title)
        assertEquals("<p>Hello</p>", stored?.content)
        assertEquals("h1", stored?.contentHash)
    }

    @Test
    fun clearsTheBodyWhenARefreshedRowCarriesADifferentContentHash() = runTest {
        store.upsertMany(listOf(makeArticle("a1", contentHash = "h1")))
        store.saveBody("a1", "<p>Hello</p>", contentHash = "h1")

        store.upsertMany(listOf(makeArticle("a1", contentHash = "h2")))

        val stored = store.getById("a1")!!
        assertNull(stored.content)
        assertEquals("h2", stored.contentHash)
    }

    @Test
    fun keepsTheBodyWhenARefreshedRowCarriesNoContentHash() = runTest {
        store.upsertMany(listOf(makeArticle("a1", contentHash = "h1")))
        store.saveBody("a1", "<p>Hello</p>", contentHash = "h1")

        store.upsertMany(listOf(makeArticle("a1", contentHash = null)))

        val stored = store.getById("a1")
        assertEquals("<p>Hello</p>", stored?.content)
        assertEquals("h1", stored?.contentHash)
    }

    @Test
    fun aBodySavedWithANewContentHashSurvivesAPageSyncCarryingThatHash() = runTest {
        store.upsertMany(listOf(makeArticle("a1", contentHash = "h1")))
        // The server's content changed since the row was stored; the body fetched is for h2.
        store.saveBody("a1", "<p>Current</p>", contentHash = "h2")

        store.syncPage(listOf(makeArticle("a1", contentHash = "h2")), olderThan = null, hasMore = false)

        val stored = store.getById("a1")
        assertEquals("<p>Current</p>", stored?.content)
        assertEquals("h2", stored?.contentHash)
    }

    // endregion
    // region listPrefetchCandidates

    @Test
    fun prefetchCandidatesAreUnreadWithNoCachedBodyNewestFirst() = runTest {
        store.upsertMany(
            listOf(
                makeArticle("no-body", addedAt = 100),
                makeArticle("newer-no-body", addedAt = 300),
                makeArticle("has-body", addedAt = 200),
                makeArticle("read", isRead = true, addedAt = 400),
            ),
        )
        store.saveBody("has-body", "<p>already cached</p>", contentHash = null)

        assertEquals(listOf("newer-no-body", "no-body"), store.listPrefetchCandidates(10).map { it.id })
    }

    @Test
    fun prefetchCandidatesRespectTheLimit() = runTest {
        store.upsertMany(
            listOf(makeArticle("a", addedAt = 100), makeArticle("b", addedAt = 200), makeArticle("c", addedAt = 300)),
        )

        assertEquals(listOf("c", "b"), store.listPrefetchCandidates(2).map { it.id })
    }

    // endregion
    // region evictBodiesOutsideCap

    @Test
    fun evictionClearsBodiesOutsideTheCapKeepingTheMostRecent() = runTest {
        store.upsertMany(listOf(makeArticle("old", addedAt = 100), makeArticle("newer", addedAt = 200)))
        store.saveBody("old", "<p>old</p>", contentHash = null)
        store.saveBody("newer", "<p>newer</p>", contentHash = null)

        store.evictBodiesOutsideCap(1)

        assertNull(store.getById("old")!!.content)
        assertEquals("<p>newer</p>", store.getById("newer")?.content)
    }

    @Test
    fun evictionTouchesOnlyTheBody() = runTest {
        store.upsertMany(listOf(makeArticle("old", title = "Old", addedAt = 100)))
        store.saveBody("old", "<p>old</p>", contentHash = null)

        store.evictBodiesOutsideCap(0)

        assertEquals(makeArticle("old", title = "Old", addedAt = 100), store.getById("old"))
    }

    // endregion
    // region updateUserState

    @Test
    fun updatesUserStateFieldsIndependently() = runTest {
        store.upsertMany(listOf(makeArticle("a1")))

        store.updateUserState("a1", isFavorite = true)
        assertEquals(makeArticle("a1", isFavorite = true), store.getById("a1"))

        store.updateUserState("a1", isRead = true, readAt = date(500))
        val read = makeArticle("a1", isRead = true, isFavorite = true).copy(readAt = date(500))
        assertEquals(read, store.getById("a1"))

        store.updateUserState("a1", scrollPosition = 0.42)
        assertEquals(read.copy(scrollPosition = 0.42), store.getById("a1"))

        store.updateUserState("a1", isRead = false, isFavorite = false)
        assertEquals(
            makeArticle("a1").copy(readAt = date(500), scrollPosition = 0.42), store.getById("a1"),
        )
    }

    @Test
    fun updateUserStateDoesNothingWhenTheIdIsNotFound() = runTest {
        store.updateUserState("missing", isRead = true)

        assertNull(store.getById("missing"))
    }

    // endregion
    // region remove

    @Test
    fun removeDeletesASingleArticle() = runTest {
        store.upsertMany(listOf(makeArticle("a1"), makeArticle("a2")))

        store.remove("a1")

        assertEquals(listOf("a2"), storedIDs())
    }

    // endregion
    // region outbox guard on upsertMany

    @Test
    fun preservesAPendingOfflineChangeWhenAListSyncArrivesBeforeTheDrain() = runTest {
        store.upsertMany(listOf(makeArticle("a1", title = "Original", isFavorite = false)))
        store.updateUserState("a1", isFavorite = true)
        enqueue("a1", Outbox.Field.IS_FAVORITE, """{"is_favorite":true}""")

        // A list sync arrives before the outbox drains, carrying the server's stale value.
        store.upsertMany(listOf(makeArticle("a1", title = "Refreshed", isFavorite = false)))

        val stored = store.getById("a1")!!
        assertTrue(stored.isFavorite)
        assertEquals("Refreshed", stored.title)
    }

    @Test
    fun freezesEveryUserStateColumnWhileAnyOutboxRowExists() = runTest {
        store.upsertMany(listOf(makeArticle("a1")))
        store.updateUserState("a1", isRead = true, isFavorite = true, scrollPosition = 0.5, readAt = date(500))
        enqueue("a1", Outbox.Field.STATUS, """{"status":"completed"}""")

        store.upsertMany(listOf(makeArticle("a1")))

        val stored = store.getById("a1")!!
        assertTrue(stored.isRead)
        assertTrue(stored.isFavorite)
        assertEquals(0.5, stored.scrollPosition)
        assertEquals(date(500), stored.readAt)
    }

    @Test
    fun doesNotResurrectAnArticleWithAPendingArchive() = runTest {
        store.upsertMany(listOf(makeArticle("a1")))
        store.remove("a1")
        enqueue("a1", Outbox.Field.STATUS, """{"status":"archived"}""")

        // The next list sync still sees the article server-side.
        store.upsertMany(listOf(makeArticle("a1")))

        assertNull(store.getById("a1"))
    }

    @Test
    fun resumesNormalSyncingOnceTheOutboxRowIsGone() = runTest {
        val payload = """{"is_favorite":true}"""
        store.upsertMany(listOf(makeArticle("a1", isFavorite = true)))
        enqueue("a1", Outbox.Field.IS_FAVORITE, payload)

        // The drain succeeded and removed its row.
        database.tables().outbox().delete("a1", Outbox.Field.IS_FAVORITE, payload)

        store.upsertMany(listOf(makeArticle("a1", isFavorite = false)))

        assertFalse(store.getById("a1")!!.isFavorite)
    }

    // endregion
    // region syncPage

    /** Stores a1 (300), a2 (200), a3 (100), a4 (50). */
    private suspend fun storeFour() = store.upsertMany(
        listOf(
            makeArticle("a1", addedAt = 300), makeArticle("a2", addedAt = 200),
            makeArticle("a3", addedAt = 100), makeArticle("a4", addedAt = 50),
        ),
    )

    @Test
    fun syncPageDeletesARowTheServerDropped() = runTest {
        storeFour()

        // First page: a1 and a3; a2 was archived elsewhere.
        store.syncPage(
            listOf(makeArticle("a1", addedAt = 300), makeArticle("a3", addedAt = 100)), olderThan = null, hasMore = true,
        )

        assertEquals(listOf("a1", "a3", "a4"), storedIDs())
    }

    @Test
    fun syncPageKeepsADroppedRowWithAnOutboxRow() = runTest {
        storeFour()
        enqueue("a2", Outbox.Field.LIST, """{"list":"reads"}""")

        store.syncPage(
            listOf(makeArticle("a1", addedAt = 300), makeArticle("a3", addedAt = 100)), olderThan = null, hasMore = true,
        )

        assertEquals(listOf("a1", "a2", "a3", "a4"), storedIDs())
    }

    @Test
    fun syncPageKeepsRowsOutsideTheWindowAndOnItsBoundaries() = runTest {
        storeFour()
        store.upsertMany(listOf(makeArticle("upper-tie", addedAt = 300), makeArticle("lower-tie", addedAt = 100)))

        // A middle page: newer than a3 (100), older than the previous page's last (300).
        store.syncPage(
            listOf(makeArticle("a2", addedAt = 200), makeArticle("a3", addedAt = 100)), olderThan = date(300),
            hasMore = true,
        )

        assertEquals(setOf("a1", "upper-tie", "a2", "a3", "lower-tie", "a4"), storedIDs().toSet())
    }

    @Test
    fun syncPageWindowIsUnboundedBelowOnTheLastPage() = runTest {
        storeFour()

        store.syncPage(listOf(makeArticle("a2", addedAt = 200)), olderThan = date(300), hasMore = false)

        assertEquals(listOf("a1", "a2"), storedIDs())
    }

    @Test
    fun syncPageWithAnEmptyLastPageDeletesEverythingWithoutAnOutboxRow() = runTest {
        storeFour()
        enqueue("a4", Outbox.Field.IS_FAVORITE, """{"is_favorite":true}""")

        store.syncPage(emptyList(), olderThan = null, hasMore = false)

        assertEquals(listOf("a4"), storedIDs())
    }

    @Test
    fun syncPageAppliesTheUpsertGuards() = runTest {
        store.upsertMany(listOf(makeArticle("a1", isFavorite = true, addedAt = 300)))
        enqueue("a1", Outbox.Field.IS_FAVORITE, """{"is_favorite":true}""")
        enqueue("gone", Outbox.Field.STATUS, """{"status":"archived"}""")

        store.syncPage(
            listOf(makeArticle("a1", isFavorite = false, addedAt = 300), makeArticle("gone", addedAt = 200)),
            olderThan = null, hasMore = false,
        )

        assertEquals(listOf("a1"), storedIDs())
        assertTrue(store.getById("a1")!!.isFavorite)
    }

    // endregion
    // region observations

    @Test
    fun observeReadsListsNewestFirstWithinTheLimitAndFlagsPendingSaves() = runTest {
        storeFour()
        enqueue("a2", Outbox.Field.LIST, """{"list":"reads"}""")
        enqueue("a1", Outbox.Field.IS_FAVORITE, """{"is_favorite":true}""")

        val entries = store.observeReads(limit = 3).first()

        assertEquals(listOf("a1" to false, "a2" to true, "a3" to false), entries.map { it.id to it.pendingSave })
    }

    @Test
    fun observeReadsListsEveryRowAddedSinceADateOrEveryRow() = runTest {
        storeFour()

        assertEquals(listOf("a1", "a2", "a3"), store.observeReads(addedSince = date(100)).first().map { it.id })
        assertEquals(listOf("a1", "a2", "a3", "a4"), store.observeReads().first().map { it.id })
    }

    @Test
    fun observeReadsEmitsAfterUpsertRemoveAndAnOutboxChange() = runTest {
        val reads = follow(store.observeReads(limit = 10))
        assertEquals(emptyList<ReadsEntry>(), reads.receive())

        store.upsertMany(listOf(makeArticle("a1")))
        assertEquals(listOf("a1"), reads.receive().map { it.id })

        enqueue("a1", Outbox.Field.LIST, """{"list":"reads"}""")
        assertEquals(listOf(true), reads.receive().map { it.pendingSave })

        store.remove("a1")
        assertEquals(emptyList<ReadsEntry>(), reads.receive())
    }

    @Test
    fun observeArticleFollowsOneArticle() = runTest {
        val article = follow(store.observeArticle("a1"))
        assertNull(article.receive())

        store.upsertMany(listOf(makeArticle("a1")))
        assertEquals("a1", article.receive()?.id)

        store.updateUserState("a1", isFavorite = true)
        assertTrue(article.receive()!!.isFavorite)
    }

    @Test
    fun observeStoredIDsFollowsInsertsAndDeletes() = runTest {
        val ids = follow(store.observeStoredIDs())
        assertEquals(emptySet<String>(), ids.receive())

        store.upsertMany(listOf(makeArticle("a1"), makeArticle("a2")))
        assertEquals(setOf("a1", "a2"), ids.receive())

        store.remove("a1")
        assertEquals(setOf("a2"), ids.receive())
    }

    // endregion
}
