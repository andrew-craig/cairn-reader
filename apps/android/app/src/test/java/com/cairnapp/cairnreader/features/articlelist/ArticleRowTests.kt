package com.cairnapp.cairnreader.features.articlelist

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.relativeDayLabel
import com.cairnapp.cairnreader.support.date
import com.cairnapp.cairnreader.support.storedArticle
import kotlin.time.Duration.Companion.days
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

class ReadProgressTests {
    private fun article(isRead: Boolean = false, scrollPosition: Double? = null) =
        storedArticle("a1").copy(isRead = isRead, scrollPosition = scrollPosition)

    @Test
    fun isFalseWithNoSavedProgress() {
        assertFalse(article().isPartiallyRead)
        assertFalse(article(scrollPosition = 0.0).isPartiallyRead)
    }

    @Test
    fun isTrueWithProgressBetweenZeroAndOne() {
        assertTrue(article(scrollPosition = 0.4).isPartiallyRead)
        assertTrue(article(scrollPosition = 1.0).isPartiallyRead)
    }

    @Test
    fun ignoresLegacyPixelOffsets() {
        assertFalse(article(scrollPosition = 350.0).isPartiallyRead)
    }

    @Test
    fun isFalseOnceTheArticleIsRead() {
        assertFalse(article(isRead = true, scrollPosition = 0.5).isPartiallyRead)
    }
}

@RunWith(AndroidJUnit4::class)
class ArticleRowTests {
    private val now = date(1_700_000_000)

    @Test
    fun detailsJoinAuthorDateAndReadingTime() {
        val published = now - 3.days
        val article = storedArticle("a1").copy(author = "Jane Doe", publishedDate = published, readingTime = 5)

        assertEquals("Jane Doe · ${published.relativeDayLabel(now)} · 5 min", ArticleRow.details(article, now))
    }

    @Test
    fun detailsFallBackToTheDomainAndLeaveOutWhatIsUnknown() {
        val article = storedArticle("a1").copy(url = "https://www.example.com/post")
        assertEquals("example.com", ArticleRow.details(article, now))

        assertEquals("", ArticleRow.details(article.copy(author = "", url = "not a url"), now))
    }
}
