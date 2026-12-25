package com.cairnapp.cairnreader.models

import com.cairnapp.cairnreader.services.Envelope
import com.cairnapp.cairnreader.services.HTTPClient
import com.cairnapp.cairnreader.services.Page
import com.cairnapp.cairnreader.support.Fixtures
import com.cairnapp.cairnreader.support.assertThrows
import com.cairnapp.cairnreader.support.date
import com.cairnapp.cairnreader.support.jsonObject
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private inline fun <reified Value> decode(json: String): Value = HTTPClient.json.decodeFromString(json)

class ModelDecodingTests {
    @Test
    fun listPage() {
        val page = decode<Page<UserContentResponse>>(Fixtures.listPage)
        assertEquals(2, page.data.size)
        assertEquals(Page.Pagination(cursor = "next-cursor", hasMore = true, limit = 20), page.pagination)

        val item = page.data[0]
        assertEquals("content-1", item.contentId)
        assertEquals(ContentStatus.UNREAD, item.status)
        assertEquals(ContentList.READS, item.list)
        assertNull(item.scrollPosition)
        assertEquals(Instant.fromEpochSeconds(1_736_935_200), item.addedAt)
        assertNull(item.content?.cleanedHtml)
        assertEquals(2, item.content?.imageUrls?.size)
        assertEquals(0.4, page.data[1].scrollPosition)
    }

    @Test
    fun fractionalSecondDates() {
        val item = decode<UserContentResponse>(Fixtures.userContent())
        assertEquals(date(1_737_027_000.5), item.updatedAt)
        assertEquals(Instant.fromEpochSeconds(1_736_931_600, 123_456_000), item.content?.createdAt)
    }

    @Test
    fun detail() {
        val detail = decode<Envelope<UserContentResponse>>(Fixtures.detail).data
        assertEquals("<p>Body</p>", detail.content?.cleanedHtml)
    }

    @Test
    fun subscriptions() {
        val response = decode<Envelope<UnifiedSubscriptionsResponse>>(Fixtures.subscriptions).data
        assertEquals(2, response.totalCount)
        assertEquals(listOf(SubscriptionType.EMAIL), response.failedSources)
        val (rss, email) = response.subscriptions
        assertEquals(SubscriptionType.RSS, rss.type)
        assertEquals(ContentList.FEED, rss.list)
        assertEquals("feed-1", rss.rssData?.feedId)
        assertNull(rss.emailData)
        assertEquals("news@example.com", email.emailData?.emailAddress)
        assertEquals("Weekly", email.description)
    }

    @Test
    fun socialAccounts() {
        val detected = decode<DetectURLResponse>(
            """
            {"url": "https://mastodon.social/@alice.rss", "type": "feed", "title": "Alice",
             "social": {"platform": "mastodon", "handle": "@alice@mastodon.social"}}
            """,
        )
        assertEquals(SocialIdentity("mastodon", "@alice@mastodon.social"), detected.social)

        val subscription = decode<UnifiedSubscription>(
            """
            {"id": "sub-2", "type": "rss", "title": "Alice", "subscribed_at": "2025-01-01T00:00:00Z", "list": "feed",
             "rss_data": {"feed_id": "feed-2", "feed_url": "https://mastodon.social/@alice.rss",
                          "social": {"platform": "mastodon", "handle": "@alice@mastodon.social"}}}
            """,
        )
        assertEquals("@alice@mastodon.social", subscription.rssData?.social?.handle)
    }

    @Test
    fun detectAndDiscover() {
        val detected =
            decode<DetectURLResponse>("""{"url": "https://example.com/feed.xml", "type": "feed", "title": null}""")
        assertEquals(DetectURLResponse("https://example.com/feed.xml", URLType.FEED), detected)

        val discovered =
            decode<DiscoverFeedResponse>("""{"feeds": [{"url": "https://example.com/feed.xml", "title": ""}]}""")
        assertEquals(listOf(DiscoveredFeed("https://example.com/feed.xml", "")), discovered.feeds)
    }

    @Test
    fun addURL() {
        val feed = decode<Envelope<AddURLResponse>>(Fixtures.addFeed).data as AddURLResponse.Feed
        assertEquals("feed-1", feed.feedId)
        assertEquals(ContentList.FEED, feed.subscription.list)

        val page = decode<Envelope<AddURLResponse>>(Fixtures.addPage).data as AddURLResponse.Page
        assertEquals("content-1", page.content.contentId)
    }

    @Test
    fun extractionFeedback() {
        val response = decode<Envelope<ExtractionFeedbackResponse>>(Fixtures.feedback).data
        assertEquals(
            listOf(ExtractionFeedbackCategory.BODY_MISSING_CONTENT, ExtractionFeedbackCategory.LEAD_IMAGE),
            response.categories,
        )
        assertNull(response.comment)
        assertEquals(ExtractionFeedbackResponse.Status.OPEN, response.status)
    }

    @Test
    fun authResponse() {
        val response = decode<Envelope<AuthResponse>>(Fixtures.auth).data
        assertEquals(3600, response.expiresIn)
        assertTrue(response.refreshToken.startsWith("k3J9"))
        assertNull(response.user.email)
        assertNull(response.user.lastLoginAt)
        assertFalse(response.user.emailVerified)
    }

    @Test
    fun requestsEncodeSnakeCase() {
        val feedback =
            ExtractionFeedbackRequest(listOf(ExtractionFeedbackCategory.BODY_EXTRA_CONTENT), comment = "Footer kept")
        assertTrue(HTTPClient.encode(feedback).contains("\"body_extra_content\""))

        val add = AddURLRequest("https://example.com/feed.xml", type = URLType.FEED, list = ContentList.FEED)
        assertEquals(
            jsonObject("""{"url":"https://example.com/feed.xml","type":"feed","list":"feed"}"""),
            jsonObject(HTTPClient.encode(add)),
        )
    }

    /** Android only: Swift's `Codable` always behaves so. */
    @Test
    fun anUnknownEnumValueFailsTheDecoding() = runTest {
        assertThrows<SerializationException> { decode<UserContentResponse>(Fixtures.userContent(status = "new")) }
    }
}

class ArticleTests {
    private fun article(json: String) = Article(decode<UserContentResponse>(json))

    @Test
    fun summary() {
        val article = article(Fixtures.userContent())
        assertEquals(
            Article(
                id = "content-1", url = "https://example.com/article", title = "Test Article",
                description = "A test description", contentHash = "abc123",
                imageUrl = "https://example.com/image.jpg", author = "John Doe",
                publishedDate = Instant.fromEpochSeconds(1_736_496_000), readingTime = 5, isRead = false,
                isFavorite = false, list = ContentList.READS, addedAt = Instant.fromEpochSeconds(1_736_935_200),
            ),
            article,
        )
    }

    @Test
    fun detailCarriesBody() {
        assertEquals("<p>Body</p>", Article(decode<Envelope<UserContentResponse>>(Fixtures.detail).data).content)
    }

    @Test
    fun completedIsRead() {
        val article = article(Fixtures.userContent(status = "completed", extra = ", \"scroll_position\": 0.4"))
        assertTrue(article.isRead)
        assertEquals(date(1_737_027_000.5), article.readAt)
        assertEquals(0.4, article.scrollPosition)
    }

    @Test
    fun readingTime() {
        for ((words, minutes) in listOf(1000 to 5, 1001 to 6, 1 to 1, 0 to null)) {
            val content = Fixtures.summary.replace("\"word_count\": 1000", "\"word_count\": $words")
            assertEquals(minutes, article(Fixtures.userContent(content = content)).readingTime)
        }
    }

    @Test
    fun zeroScrollPositionIsNotStarted() {
        assertNull(article(Fixtures.userContent(extra = ", \"scroll_position\": 0")).scrollPosition)
    }

    @Test
    fun missingContentFallsBack() {
        val article = article(Fixtures.userContent(status = "completed", content = null))
        assertEquals("content-1", article.id)
        assertEquals("", article.url)
        assertEquals("Unknown Article", article.title)
        assertEquals("", article.description)
        assertTrue(article.isRead)
        assertNull(article.readAt)
        assertNull(article.readingTime)
    }
}
