package com.cairnapp.cairnreader.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.ContentStatus
import com.cairnapp.cairnreader.models.HttpError
import com.cairnapp.cairnreader.models.NetworkError
import com.cairnapp.cairnreader.models.UpdateUserContentRequest
import com.cairnapp.cairnreader.services.AuthError
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.Fixtures
import com.cairnapp.cairnreader.support.OutboxHarness
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.StubServer.Companion.json
import com.cairnapp.cairnreader.support.StubServer.Companion.offline
import com.cairnapp.cairnreader.support.jsonObject
import com.cairnapp.cairnreader.support.storedArticle
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private val favoriteTrue = UpdateUserContentRequest(isFavorite = true)
private const val FAVORITE_TRUE = """{"is_favorite":true}"""
private val FAVORITE = Outbox.Field.IS_FAVORITE
private val nope = json(422, AuthFixtures.errorBody("nope"))

@RunWith(AndroidJUnit4::class)
class OutboxEnqueueTests {
    private val harness = OutboxHarness(OutboxHarness.ok)

    @Test
    fun coalescesRepeatedWritesAndPreservesCreatedAt() = runTest {
        harness.seed("a1", Outbox.Field.SCROLL_POSITION, """{"scroll_position":0.1}""", createdAt = 5)

        harness.enqueue("a1", Outbox.Field.SCROLL_POSITION, UpdateUserContentRequest(scrollPosition = 0.9))

        assertEquals(
            listOf(OutboxEntity("a1", Outbox.Field.SCROLL_POSITION, """{"scroll_position":0.9}""", createdAt = 5)),
            harness.rows(),
        )
    }

    @Test
    fun keepsSeparateRowsForDifferentFieldsOnTheSameArticle() = runTest {
        harness.enqueue("a1", FAVORITE, favoriteTrue)
        harness.enqueue("a1", Outbox.Field.SCROLL_POSITION, UpdateUserContentRequest(scrollPosition = 0.5))

        harness.outbox.drain()

        assertEquals(2, harness.patches.size)
    }

    @Test
    fun doesNotDisturbADifferentArticlesRows() = runTest {
        harness.enqueue("a1", FAVORITE, favoriteTrue)
        harness.enqueue("a2", Outbox.Field.STATUS, UpdateUserContentRequest(status = ContentStatus.ARCHIVED))

        harness.outbox.drain()

        assertEquals(
            mapOf("a1" to jsonObject(FAVORITE_TRUE), "a2" to jsonObject("""{"status":"archived"}""")),
            harness.patches.toMap(),
        )
    }
}

@RunWith(AndroidJUnit4::class)
class OutboxDrainOrderingTests {
    private val harness = OutboxHarness(OutboxHarness.ok)

    @Test
    fun replaysRowsInCreatedAtOrder() = runTest {
        harness.seed("a2", FAVORITE, FAVORITE_TRUE, createdAt = 200)
        harness.seed("a1", FAVORITE, FAVORITE_TRUE, createdAt = 100)

        harness.outbox.drain()

        assertEquals(listOf("a1", "a2"), harness.patches.map { it.first })
    }

    @Test
    fun breaksACreatedAtTieWithInsertionOrder() = runTest {
        // Not the order of the primary key, which the rows would come back in without the tie-break.
        harness.seed("second", FAVORITE, FAVORITE_TRUE, createdAt = 500)
        harness.seed("first", FAVORITE, FAVORITE_TRUE, createdAt = 500)

        harness.outbox.drain()

        assertEquals(listOf("second", "first"), harness.patches.map { it.first })
    }
}

@RunWith(AndroidJUnit4::class)
class OutboxDrainOutcomeTests {
    @Test
    fun aSuccessfulWriteDeletesTheRow() = runTest {
        val harness = OutboxHarness(OutboxHarness.ok)
        harness.enqueue("a1", FAVORITE, favoriteTrue)

        harness.outbox.drain()

        assertTrue(harness.rows().isEmpty())
    }

    @Test
    fun aDefinitiveRejectionDropsTheRowAndContinuesTheBatch() = runTest {
        val harness = OutboxHarness(StubServer(nope, OutboxHarness.ok))
        harness.seed("a1", FAVORITE, FAVORITE_TRUE, createdAt = 1)
        harness.seed("a2", FAVORITE, FAVORITE_TRUE, createdAt = 2)

        harness.outbox.drain()

        assertTrue(harness.rows().isEmpty())
        assertEquals(2, harness.patches.size)
    }

    @Test
    fun aTransientFailureKeepsTheRowAndHaltsTheBatch() = runTest {
        val replies = listOf(
            offline, json(401, AuthFixtures.errorBody("Unauthorized")),
            json(500, AuthFixtures.errorBody("Server error")),
        )
        for (reply in replies) {
            val harness = OutboxHarness(reply)
            harness.seed("a1", FAVORITE, FAVORITE_TRUE, createdAt = 1)
            harness.seed("a2", FAVORITE, FAVORITE_TRUE, createdAt = 2)

            harness.outbox.drain()

            assertEquals(listOf("a1"), harness.patches.map { it.first })
            assertEquals(listOf("a1", "a2"), harness.rows().map { it.articleID })
        }
    }

    @Test
    fun noSessionKeepsTheRows() = runTest {
        val harness = OutboxHarness(OutboxHarness.ok, session = null)
        harness.enqueue("a1", FAVORITE, favoriteTrue)

        harness.outbox.drain()

        assertTrue(harness.server.requests.isEmpty())
        assertEquals(1, harness.rows().size)
    }

    @Test
    fun drainReportsADroppedRow() = runTest {
        val harness = OutboxHarness(StubServer(OutboxHarness.ok, nope))
        harness.seed("a1", FAVORITE, FAVORITE_TRUE, createdAt = 1)
        assertFalse(harness.outbox.drain())

        harness.seed("a2", FAVORITE, FAVORITE_TRUE, createdAt = 2)
        assertTrue(harness.outbox.drain())
    }

    @Test
    fun aSecondDrainRetriesAHaltedRow() = runTest {
        val harness = OutboxHarness(StubServer(offline, OutboxHarness.ok))
        harness.enqueue("a1", FAVORITE, favoriteTrue)

        harness.outbox.drain()
        assertEquals(1, harness.rows().size)
        harness.outbox.drain()

        assertTrue(harness.rows().isEmpty())
    }

    @Test
    fun classifiesErrors() {
        assertTrue(Outbox.isRetryable(NetworkError.Unreachable()))
        assertTrue(Outbox.isRetryable(NetworkError.Timeout()))
        assertTrue(Outbox.isRetryable(HttpError(401, null)))
        assertTrue(Outbox.isRetryable(HttpError(500, null)))
        assertTrue(Outbox.isRetryable(HttpError(503, null)))
        assertFalse(Outbox.isRetryable(HttpError(404, null)))
        assertFalse(Outbox.isRetryable(HttpError(422, null)))
        assertFalse(Outbox.isRetryable(AuthError.SessionExpired()))
    }

    /** What makes the You tab's bookmarks count stale (YouModelTests on iOS). */
    @Test
    fun onlyAnAcceptedFavouriteIsAnnounced() = runTest {
        val harness = OutboxHarness(StubServer(OutboxHarness.ok, OutboxHarness.ok, nope))
        harness.seed("a1", Outbox.Field.STATUS, """{"status":"completed"}""", createdAt = 1)
        harness.seed("a2", FAVORITE, FAVORITE_TRUE, createdAt = 2)
        harness.seed("a3", FAVORITE, FAVORITE_TRUE, createdAt = 3)

        harness.outbox.drain()
        harness.outbox.stop()

        assertEquals(listOf(Unit), harness.outbox.favoriteChanges.toList())
    }
}

@RunWith(AndroidJUnit4::class)
class OutboxSaveToReadsTests {
    private val saveToReads = UpdateUserContentRequest(list = ContentList.READS)

    @Test
    fun replaysAListRowAndKeepsTheStoredArticle() = runTest {
        val harness = OutboxHarness(OutboxHarness.ok)
        harness.store.upsertMany(listOf(storedArticle("a1")))
        harness.enqueue("a1", Outbox.Field.LIST, saveToReads)

        harness.outbox.drain()

        assertEquals(listOf("a1" to jsonObject("""{"list":"reads"}""")), harness.patches)
        assertTrue(harness.rows().isEmpty())
        assertNotNull(harness.store.getById("a1"))
    }

    @Test
    fun aRejectedSaveDeletesTheArticleAndYieldsARejection() = runTest {
        val harness = OutboxHarness(json(404, Fixtures.error404))
        harness.store.upsertMany(listOf(storedArticle("a1")))
        harness.enqueue("a1", Outbox.Field.LIST, saveToReads)

        harness.outbox.drain()

        assertTrue(harness.rows().isEmpty())
        assertNull(harness.store.getById("a1"))
        assertEquals(listOf(Outbox.Rejection("a1", Outbox.Field.LIST)), harness.finishedRejections())
    }
}

@RunWith(AndroidJUnit4::class)
class OutboxRejectionTests {
    @Test
    fun aRejectedArchiveYieldsARejection() = runTest {
        val harness = OutboxHarness(json(404, Fixtures.error404))
        harness.enqueue("a1", Outbox.Field.STATUS, UpdateUserContentRequest(status = ContentStatus.ARCHIVED))

        harness.outbox.drain()

        assertTrue(harness.rows().isEmpty())
        assertEquals(listOf(Outbox.Rejection("a1", Outbox.Field.STATUS)), harness.finishedRejections())
    }

    @Test
    fun otherDroppedEditsYieldNone() = runTest {
        val harness = OutboxHarness(nope)
        harness.enqueue("a1", Outbox.Field.STATUS, UpdateUserContentRequest(status = ContentStatus.COMPLETED))
        harness.enqueue("a2", FAVORITE, favoriteTrue)

        harness.outbox.drain()

        assertTrue(harness.rows().isEmpty())
        assertTrue(harness.finishedRejections().isEmpty())
    }
}

@RunWith(AndroidJUnit4::class)
class OutboxWritePathTests {
    /**
     * Favourite offline, unfavourite online before the drain: the server must end on `false`, never
     * see the older `true` after it.
     */
    @Test
    fun favouriteOfflineThenUnfavouriteOnlineEndsFalse() = runTest {
        val online = AtomicBoolean(false)
        val harness = OutboxHarness(StubServer { if (online.get()) OutboxHarness.ok else offline })
        harness.store.upsertMany(listOf(storedArticle("a1")))

        harness.mutations.setFavorite("a1", isFavorite = true)
        harness.outbox.drain()
        assertEquals(1, harness.rows().size)

        online.set(true)
        harness.mutations.setFavorite("a1", isFavorite = false)
        harness.outbox.drain()

        assertTrue(harness.rows().isEmpty())
        assertEquals(jsonObject("""{"is_favorite":false}"""), harness.patches.last().second)
        assertFalse(harness.store.getById("a1")!!.isFavorite)
    }

    /**
     * An edit coalesced into a row while its old payload is in flight stays queued and is sent by
     * the next drain.
     */
    @Test
    fun aPayloadReplacedMidRequestIsNotLost() = runTest {
        val first = AtomicBoolean(true)
        lateinit var harness: OutboxHarness
        harness = OutboxHarness(
            StubServer {
                if (first.getAndSet(false)) {
                    runBlocking { harness.enqueue("a1", FAVORITE, UpdateUserContentRequest(isFavorite = false)) }
                }
                OutboxHarness.ok
            },
        )
        harness.enqueue("a1", FAVORITE, favoriteTrue)

        harness.outbox.drain()
        assertEquals(listOf("""{"is_favorite":false}"""), harness.rows().map { it.payload })
        harness.outbox.drain()

        assertEquals(
            listOf(jsonObject(FAVORITE_TRUE), jsonObject("""{"is_favorite":false}""")),
            harness.patches.map { it.second },
        )
        assertTrue(harness.rows().isEmpty())
    }

    @Test
    fun requestsAfterStopAreIgnored() = runTest {
        val harness = OutboxHarness(OutboxHarness.ok)
        harness.enqueue("a1", FAVORITE, favoriteTrue)
        harness.outbox.stop()

        assertFalse(harness.outbox.drain())

        assertTrue(harness.server.requests.isEmpty())
        assertEquals(1, harness.rows().size)
    }
}
