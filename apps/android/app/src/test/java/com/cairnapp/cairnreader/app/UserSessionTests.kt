package com.cairnapp.cairnreader.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.UpdateUserContentRequest
import com.cairnapp.cairnreader.models.User
import com.cairnapp.cairnreader.store.AppDatabase
import com.cairnapp.cairnreader.store.FeedCache
import com.cairnapp.cairnreader.store.Outbox
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.SyncFixtures
import com.cairnapp.cairnreader.support.SyncHarness
import com.cairnapp.cairnreader.support.assertThrows
import com.cairnapp.cairnreader.support.context
import com.cairnapp.cairnreader.support.makeAuth
import com.cairnapp.cairnreader.support.storedArticle
import com.cairnapp.cairnreader.support.temporaryCache
import com.cairnapp.cairnreader.support.temporaryFile
import java.util.UUID
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UserSessionTests {
    /** A session for [user] with its files where the app keeps them; its server is unreachable. */
    private fun signIn(user: User) = UserSession(
        user, makeAuth(StubServer()), isOnline = { true }, AppDatabase(context, AppDatabase.file(context, user.id)),
        FeedCache(FeedCache.file(context, user.id)),
    )

    private fun user() = AuthFixtures.user.copy(id = UUID.randomUUID().toString())

    @Test
    fun closeCancelsAndAwaitsWorkBeforeErasingTheDatabase() = runTest {
        val file = temporaryFile("store.sqlite")
        val session = UserSession(
            AuthFixtures.user, makeAuth(StubServer()), isOnline = { true }, AppDatabase(context, file),
            temporaryCache(),
        )
        session.articles.upsertMany(listOf(storedArticle("a1")))
        val started = CompletableDeferred<Unit>()
        val fileExistedWhenWorkEnded = CompletableDeferred<Boolean>()

        session.start {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                fileExistedWhenWorkEnded.complete(file.exists())
            }
        }
        started.await()

        session.close()

        assertTrue(fileExistedWhenWorkEnded.await())
        assertFalse(file.exists())
    }

    @Test
    fun startDoesNothingOnceClosed() = runTest {
        val session = SyncHarness(StubServer()).session
        session.close()
        var ran = false

        session.start { ran = true }
        Thread.sleep(50)

        assertFalse(ran)
    }

    @Test
    fun closeDuringADrainLeavesNoRequestOrWriteAfterwards() = runTest {
        val entered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val harness = SyncHarness(
            StubServer {
                entered.countDown()
                gate.await()
                SyncFixtures.ok
            },
        )
        repeat(20) {
            harness.enqueue("a$it", Outbox.Field.IS_FAVORITE, UpdateUserContentRequest(isFavorite = true))
        }
        harness.sync.requestDrain()
        entered.await()

        harness.session.close()
        gate.countDown()
        Thread.sleep(50)

        assertEquals(1, harness.server.requests.size)
        assertThrows<AppDatabase.ClosedException> { harness.session.database.tables() }
    }

    @Test
    fun closeDuringAPageFetchLeavesNoRequestOrWriteAfterwards() = runTest {
        val entered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val harness = SyncHarness(
            StubServer {
                entered.countDown()
                gate.await()
                StubServer.json(200, SyncFixtures.readsPage(listOf("a1")))
            },
            online = false,
        )
        val fetch = async(start = CoroutineStart.UNDISPATCHED) { harness.sync.syncReads(after = null) }
        entered.await()

        harness.session.close()
        gate.countDown()
        fetch.join()
        Thread.sleep(50)

        assertTrue(fetch.isCancelled)
        assertEquals(1, harness.server.requests.size)
        assertThrows<AppDatabase.ClosedException> { harness.session.database.tables() }
    }

    @Test
    fun signingInAfterCloseSeesAnEmptyStoreOutboxAndFeedCache() = runTest {
        val first = user()
        val session = signIn(first)
        session.articles.upsertMany(listOf(storedArticle("a1")))
        session.mutations.setFavorite("a1", isFavorite = true)
        session.feedCache.save(listOf(storedArticle("f1")))

        session.close()

        // Another account, then the same account again.
        for (next in listOf(signIn(user()), signIn(first))) {
            assertNull(next.articles.getById("a1"))
            assertTrue(next.database.tables().outbox().list().isEmpty())
            assertTrue(next.feedCache.load().isEmpty())
            next.close()
        }
    }
}
