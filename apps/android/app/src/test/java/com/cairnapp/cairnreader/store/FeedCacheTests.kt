package com.cairnapp.cairnreader.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.support.date
import com.cairnapp.cairnreader.support.temporaryCache
import com.cairnapp.cairnreader.support.temporaryFile
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLog

private val article = Article(
    id = "a1", url = "https://example.com/a1", title = "One", description = "A description", isRead = false,
    isFavorite = true, list = ContentList.FEED, addedAt = date(1.5), scrollPosition = 0.25,
)

@RunWith(AndroidJUnit4::class)
class FeedCacheTests {
    @Test
    fun roundTripsASavedPage() = runTest {
        val cache = temporaryCache()
        cache.save(listOf(article))
        assertEquals(listOf(article), cache.load())
    }

    @Test
    fun loadsAnEmptyListWhenNothingIsCached() = runTest {
        assertTrue(temporaryCache().load().isEmpty())
    }

    @Test
    fun loadsAnEmptyListWhenTheCachedValueIsCorrupt() = runTest {
        val file = temporaryFile("feed.json")
        file.writeText("{private text")
        assertTrue(FeedCache(file).load().isEmpty())
        // Android only: the parser's exception quotes the content.
        val logged = ShadowLog.getLogs().joinToString { "${it.msg} ${it.throwable?.stackTraceToString()}" }
        assertTrue(logged, "Decoding the cached Feed failed" in logged)
        assertFalse(logged, "private" in logged)
    }

    @Test
    fun clearRemovesTheSnapshot() = runTest {
        val cache = temporaryCache()
        cache.save(listOf(article))
        cache.clear()
        assertTrue(cache.load().isEmpty())
    }

    @Test
    fun aLoadDuringASaveDoesNotLoseIt() = runTest {
        val cache = temporaryCache()
        cache.save(emptyList())
        repeat(200) {
            val page = listOf(article.copy(title = "$it"))
            val loading = launch { cache.load() }
            cache.save(page)
            loading.join()
            assertEquals(page, cache.load())
        }
    }
}
