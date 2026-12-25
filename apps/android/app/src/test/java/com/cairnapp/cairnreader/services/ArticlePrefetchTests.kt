package com.cairnapp.cairnreader.services

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.HttpError
import com.cairnapp.cairnreader.models.NetworkError
import com.cairnapp.cairnreader.store.ArticleStore
import com.cairnapp.cairnreader.support.date
import com.cairnapp.cairnreader.support.inMemoryDatabase
import com.cairnapp.cairnreader.support.storedArticle
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private fun article(id: String, addedAt: Int = 1000, body: String? = null): Article =
    storedArticle(id).copy(addedAt = date(addedAt), content = body)

@RunWith(AndroidJUnit4::class)
class ArticlePrefetchTests {
    private val store = ArticleStore(inMemoryDatabase())

    /** The ids a prefetch asked bodies for, in order. */
    private val attempts = CopyOnWriteArrayList<String>()

    private fun prefetch(online: Boolean = true, fetch: suspend (String) -> String? = { "body-$it" }) =
        ArticlePrefetch(store, isOnline = { online }) { id ->
            attempts += id
            fetch(id)?.let { ArticlePrefetch.Body(it, null) }
        }

    private suspend fun body(id: String): String? = store.getById(id)!!.content

    /**
     * Stores `ArticlePrefetch.LIMIT + 1` articles with bodies, newer than any candidate, named
     * "cached-0" (the oldest) upwards, so one cached body lies outside the cap.
     */
    private suspend fun storeBodiesBeyondTheCap() = store.upsertMany(
        (0..ArticlePrefetch.LIMIT).map { article("cached-$it", addedAt = 10_000 + it, body = "cached") },
    )

    @Test
    fun neverPrefetchesWhileOffline() = runTest {
        storeBodiesBeyondTheCap()
        store.upsertMany(listOf(article("a1")))

        prefetch(online = false).run()

        assertTrue(attempts.isEmpty())
        assertEquals("cached", body("cached-0")) // nothing evicted
    }

    @Test
    fun downloadsAndStoresABodyForEveryCandidate() = runTest {
        store.upsertMany(listOf(article("a1"), article("a2")))

        prefetch().run()

        assertEquals("body-a1", body("a1"))
        assertEquals("body-a2", body("a2"))
    }

    @Test
    fun evictsBodiesOutsideTheCapAfterTheBatch() = runTest {
        storeBodiesBeyondTheCap()
        store.upsertMany(listOf(article("a1")))

        prefetch().run()

        assertNull(body("cached-0"))
        assertEquals("cached", body("cached-1"))
    }

    @Test
    fun skipsACandidateThatFailsWithANonNetworkErrorAndContinues() = runTest {
        store.upsertMany(listOf(article("bad", addedAt = 2000), article("good", addedAt = 1000)))

        prefetch { if (it == "bad") throw HttpError(500, null) else "body-$it" }.run()

        assertEquals("body-good", body("good"))
        assertNull(body("bad"))
    }

    @Test
    fun abortsOnTheFirstNetworkErrorAndStillEvicts() = runTest {
        storeBodiesBeyondTheCap()
        store.upsertMany(listOf(article("only")))

        prefetch { throw NetworkError.Unreachable() }.run()

        assertNull(body("only"))
        assertNull(body("cached-0"))
    }

    /**
     * Five candidates against three workers: the first wave (a1–a3) starts at once; a1 finds the
     * connection gone, so a4 and a5 never start, while a2 and a3 finish. The delay is virtual.
     */
    @Test
    fun neverStartsACandidateBeyondTheFirstWaveOnceAborted() = runTest {
        store.upsertMany((1..5).map { article("a$it", addedAt = 1000 - it) })

        prefetch { id ->
            if (id == "a1") throw NetworkError.Unreachable()
            delay(100.milliseconds)
            "body-$id"
        }.run()

        assertEquals(setOf("a1", "a2", "a3"), attempts.toSet())
        assertNull(body("a1"))
        assertEquals("body-a2", body("a2"))
        assertEquals("body-a3", body("a3"))
    }

    @Test
    fun aNewRunStartsOnceThePreviousFinished() = runTest {
        store.upsertMany(listOf(article("a1")))
        val failing = prefetch { throw HttpError(404, null) }

        failing.run()
        failing.run()

        assertEquals(listOf("a1", "a1"), attempts)
    }
}
