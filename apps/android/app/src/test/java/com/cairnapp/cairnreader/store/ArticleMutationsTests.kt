package com.cairnapp.cairnreader.store

import androidx.sqlite.SQLiteException
import androidx.room.useWriterConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.OutboxHarness
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.assertThrows
import com.cairnapp.cairnreader.support.date
import com.cairnapp.cairnreader.support.jsonObject
import com.cairnapp.cairnreader.support.storedArticle
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// A mutation is one transaction (store change plus outbox row) and never sends or throws for the
// backend; the drain's outcomes are OutboxTests.

/** A harness whose server is unreachable, so queued rows stay put. */
private fun offline() = OutboxHarness(OutboxHarness.unreachable)

private suspend fun stored(harness: OutboxHarness, id: String = "a1") =
    harness.store.upsertMany(listOf(storedArticle(id)))

private suspend fun OutboxHarness.payloads() = rows().map { it.payload }

@RunWith(AndroidJUnit4::class)
class ArticleMutationsTests {
    private val harness = offline()

    @Test
    fun markCompletedStoresReadAndQueuesStatus() = runTest {
        stored(harness)

        harness.mutations.markCompleted("a1", readAt = date(500))

        assertEquals(storedArticle("a1").copy(isRead = true, readAt = date(500)), harness.store.getById("a1"))
        assertEquals(listOf("""{"status":"completed"}"""), harness.payloads())
    }

    @Test
    fun markReadingQueuesStatusWithoutTouchingTheStore() = runTest {
        stored(harness)

        harness.mutations.markReading("a1")

        assertEquals(storedArticle("a1"), harness.store.getById("a1"))
        assertEquals(listOf("""{"status":"reading"}"""), harness.payloads())
    }

    @Test
    fun completedReplacesReadingInTheSameRow() = runTest {
        stored(harness)

        harness.mutations.markReading("a1")
        harness.mutations.markCompleted("a1", readAt = date(500))

        assertEquals(listOf("""{"status":"completed"}"""), harness.payloads())
    }

    @Test
    fun saveScrollPositionStoresAndQueuesUnderScrollPosition() = runTest {
        stored(harness)

        harness.mutations.saveScrollPosition("a1", fraction = 0.42)

        assertEquals(0.42, harness.store.getById("a1")?.scrollPosition)
        assertEquals(listOf(Outbox.Field.SCROLL_POSITION), harness.rows().map { it.field })
        assertEquals(listOf("""{"scroll_position":0.42}"""), harness.payloads())
    }

    @Test
    fun setFavoriteStoresAndQueues() = runTest {
        stored(harness)

        harness.mutations.setFavorite("a1", isFavorite = true)

        assertTrue(harness.store.getById("a1")!!.isFavorite)
        assertEquals(listOf(Outbox.Field.IS_FAVORITE), harness.rows().map { it.field })
        assertEquals(listOf("""{"is_favorite":true}"""), harness.payloads())
    }

    @Test
    fun archiveRemovesFromTheStoreAndQueuesArchived() = runTest {
        stored(harness)

        harness.mutations.archive("a1")

        assertNull(harness.store.getById("a1"))
        assertEquals(listOf("""{"status":"archived"}"""), harness.payloads())
    }

    @Test
    fun saveToReadsStoresAsReadsItemAddedNowAndQueuesList() = runTest {
        val before = Clock.System.now()

        harness.mutations.saveToReads(storedArticle("a1").copy(list = ContentList.FEED, content = "<p>Body</p>"))

        val article = harness.store.getById("a1")!!
        assertEquals(ContentList.READS, article.list)
        // The store keeps microseconds.
        assertTrue(article.addedAt in before - 1.milliseconds..Clock.System.now())
        assertEquals("<p>Body</p>", article.content)
        assertEquals(listOf(Outbox.Field.LIST), harness.rows().map { it.field })
        assertEquals(listOf("""{"list":"reads"}"""), harness.payloads())
    }

    @Test
    fun saveToReadsWithoutABodyStoresNone() = runTest {
        harness.mutations.saveToReads(storedArticle("a1"))

        assertNull(harness.store.getById("a1")!!.content)
    }
}

@RunWith(AndroidJUnit4::class)
class ArticleMutationsAtomicityTests {
    private val harness = offline()

    /** Makes every [statement] fail, as a full disk or a broken row would. */
    private suspend fun fail(statement: String) = harness.database.tables().useWriterConnection { connection ->
        connection.usePrepared(
            "CREATE TRIGGER fail BEFORE $statement BEGIN SELECT RAISE(ABORT, 'full'); END",
        ) { it.step() }
    }

    @Test
    fun aFailedOutboxWriteLeavesNoStoreChange() = runTest {
        fail("INSERT ON outbox")
        stored(harness, "a1")
        stored(harness, "a2")

        assertThrows<SQLiteException> { harness.mutations.markCompleted("a1", readAt = date(500)) }
        assertThrows<SQLiteException> { harness.mutations.setFavorite("a1", isFavorite = true) }
        assertThrows<SQLiteException> { harness.mutations.saveScrollPosition("a1", fraction = 0.5) }
        assertThrows<SQLiteException> { harness.mutations.archive("a2") }
        assertThrows<SQLiteException> { harness.mutations.saveToReads(storedArticle("a3")) }

        assertEquals(storedArticle("a1"), harness.store.getById("a1"))
        assertEquals(storedArticle("a2"), harness.store.getById("a2"))
        assertNull(harness.store.getById("a3"))
        assertTrue(harness.rows().isEmpty())
        assertEquals(0, harness.drainRequests.get())
    }

    @Test
    fun aFailedStoreWriteLeavesNoOutboxRow() = runTest {
        fail("UPDATE ON articles")
        stored(harness)

        assertThrows<SQLiteException> { harness.mutations.setFavorite("a1", isFavorite = true) }

        assertTrue(harness.rows().isEmpty())
    }
}

@RunWith(AndroidJUnit4::class)
class ArticleMutationsSendingTests {
    @Test
    fun aMutationSendsNothingItself() = runTest {
        val harness = OutboxHarness(OutboxHarness.ok) // its mutations never start a drain
        stored(harness)

        harness.mutations.setFavorite("a1", isFavorite = true)
        harness.mutations.archive("a1")

        assertTrue(harness.server.requests.isEmpty())
        assertEquals(2, harness.rows().size)
    }

    @Test
    fun aMutationRequestsADrainThatSendsTheQueuedEdit() = runTest {
        val harness = OutboxHarness(OutboxHarness.ok)
        stored(harness)

        harness.mutations.setFavorite("a1", isFavorite = true)
        assertEquals(1, harness.drainRequests.get())
        harness.outbox.drain()

        assertEquals(listOf("a1" to jsonObject("""{"is_favorite":true}""")), harness.patches)
        assertTrue(harness.rows().isEmpty())
    }

    @Test
    fun aMutationDoesNotThrowForTheBackendsAnswer() = runTest {
        val harness = OutboxHarness(StubServer.json(422, AuthFixtures.errorBody("nope")))
        stored(harness)

        harness.mutations.markCompleted("a1", readAt = date(500))
        harness.outbox.drain()

        assertTrue(harness.rows().isEmpty())
        // The store keeps the local state until the next Reads sync restores the server's.
        assertTrue(harness.store.getById("a1")!!.isRead)
    }
}
