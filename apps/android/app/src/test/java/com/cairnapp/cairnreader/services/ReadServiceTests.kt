package com.cairnapp.cairnreader.services

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.AddURLRequest
import com.cairnapp.cairnreader.models.AddURLResponse
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.ContentStatus
import com.cairnapp.cairnreader.models.DetectURLResponse
import com.cairnapp.cairnreader.models.DiscoveredFeed
import com.cairnapp.cairnreader.models.ExtractionFeedbackCategory
import com.cairnapp.cairnreader.models.ExtractionFeedbackRequest
import com.cairnapp.cairnreader.models.HttpError
import com.cairnapp.cairnreader.models.NetworkError
import com.cairnapp.cairnreader.models.SubscriptionType
import com.cairnapp.cairnreader.models.URLType
import com.cairnapp.cairnreader.models.UpdateUserContentRequest
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.Fixtures
import com.cairnapp.cairnreader.support.InMemorySessionStorage
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.StubServer.Companion.json
import com.cairnapp.cairnreader.support.StubServer.Companion.offline
import com.cairnapp.cairnreader.support.assertThrows
import com.cairnapp.cairnreader.support.bearer
import com.cairnapp.cairnreader.support.jsonBody
import com.cairnapp.cairnreader.support.jsonObject
import com.cairnapp.cairnreader.support.makeAuth
import com.cairnapp.cairnreader.support.query
import java.net.SocketTimeoutException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// Method, path, query and body of each call against a stub server.

private fun makeRead(server: StubServer, session: StoredSession? = AuthFixtures.valid) =
    ReadService(makeAuth(server, InMemorySessionStorage(session)), AuthFixtures.user.id)

private const val EMPTY_PAGE = """{ "data": [], "pagination": { "has_more": false, "limit": 20 } }"""
private const val USER = "/api/v1/content/user/user-1"
private val timedOut = StubServer.Reply.Failure(SocketTimeoutException())

@RunWith(AndroidJUnit4::class)
class ReadServiceContentTests {
    @Test
    fun listSendsFiltersAndPaging() = runTest {
        val server = StubServer(json(200, Fixtures.listPage))
        val page = makeRead(server).listUserContents(
            list = ContentList.FEED, status = ContentStatus.UNREAD, isFavorite = true, limit = 20, cursor = "abc+/=",
        )

        val request = server.requests.single()
        assertEquals("GET", request.method)
        assertEquals(listOf(USER), server.paths)
        assertEquals(
            mapOf("list" to "feed", "status" to "unread", "is_favorite" to "true", "limit" to "20", "cursor" to "abc+/="),
            request.query,
        )
        assertEquals("Bearer access-1", request.bearer)
        assertEquals(2, page.data.size)
        assertEquals("next-cursor", page.pagination.cursor)
    }

    @Test
    fun listOmitsUnsetFilters() = runTest {
        val server = StubServer(json(200, EMPTY_PAGE))
        val page = makeRead(server).listUserContents()

        assertNull(server.requests.single().url.query)
        assertNull(page.pagination.cursor)
        assertFalse(page.pagination.hasMore)
    }

    @Test
    fun listRetriesServerErrors() = runTest {
        val server = StubServer(json(503, AuthFixtures.errorBody("busy")), json(200, EMPTY_PAGE))
        makeRead(server).listUserContents()
        assertEquals(2, server.paths.size)
    }

    @Test
    fun countScopesToList() = runTest {
        val server = StubServer(json(200, """{ "data": { "count": 3 } }"""))
        val count = makeRead(server).countUserContents(list = ContentList.FEED, isFavorite = false)

        assertEquals(3, count)
        assertEquals(listOf("$USER/count"), server.paths)
        assertEquals(mapOf("list" to "feed", "is_favorite" to "false"), server.requests[0].query)
    }

    @Test
    fun searchScopesToList() = runTest {
        val server = StubServer(json(200, EMPTY_PAGE))
        makeRead(server).searchUserContents("go lang", list = ContentList.READS, cursor = "c1")

        assertEquals(listOf("$USER/search"), server.paths)
        assertEquals(mapOf("q" to "go lang", "list" to "reads", "cursor" to "c1"), server.requests[0].query)
    }

    @Test
    fun getContentByIdReturnsBody() = runTest {
        val server = StubServer(json(200, Fixtures.detail))
        val item = makeRead(server).getContentById("content-1")

        assertEquals("GET", server.requests[0].method)
        assertEquals(listOf("$USER/content-1"), server.paths)
        assertEquals("<p>Body</p>", item.content?.cleanedHtml)
    }

    @Test
    fun updateSendsOnlySetFields() = runTest {
        val server = StubServer(json(200, Fixtures.detail))
        makeRead(server).updateUserContent(
            "content-1", UpdateUserContentRequest(scrollPosition = 0.5, isFavorite = true),
        )

        assertEquals("PATCH", server.requests[0].method)
        assertEquals(listOf("$USER/content-1"), server.paths)
        assertEquals(jsonObject("""{"scroll_position":0.5,"is_favorite":true}"""), server.requests[0].jsonBody)
    }

    @Test
    fun moveToReadsPatchesList() = runTest {
        val server = StubServer(json(200, Fixtures.detail))
        makeRead(server).moveToReads("content-1")

        assertEquals("PATCH", server.requests[0].method)
        assertEquals(listOf("$USER/content-1"), server.paths)
        assertEquals(jsonObject("""{"list":"reads"}"""), server.requests[0].jsonBody)
    }

    @Test
    fun addURLForwardsListForFeed() = runTest {
        val server = StubServer(json(200, Fixtures.addFeed))
        val result = makeRead(server).addURL(
            AddURLRequest("https://example.com/rss", type = URLType.FEED, list = ContentList.FEED),
        )

        assertEquals("POST", server.requests[0].method)
        assertEquals(listOf(USER), server.paths)
        assertEquals(
            jsonObject("""{"url":"https://example.com/rss","type":"feed","list":"feed"}"""),
            server.requests[0].jsonBody,
        )
        assertEquals("feed-1", (result as AddURLResponse.Feed).feedId)
    }

    @Test
    fun addURLSavesPage() = runTest {
        val server = StubServer(json(200, Fixtures.addPage))
        val result = makeRead(server).addURL(AddURLRequest("https://example.com/a"))

        assertEquals(jsonObject("""{"url":"https://example.com/a"}"""), server.requests[0].jsonBody)
        assertTrue(result is AddURLResponse.Page)
    }
}

@RunWith(AndroidJUnit4::class)
class ReadServiceErrorTests {
    @Test
    fun serverErrorPassesThrough() = runTest {
        val read = makeRead(StubServer(json(404, Fixtures.error404)))
        assertEquals(HttpError(404, "content not found"), assertThrows<HttpError> { read.getContentById("content-1") })
    }

    @Test
    fun unreachablePassesThrough() = runTest {
        assertThrows<NetworkError.Unreachable> { makeRead(StubServer(offline)).moveToReads("content-1") }
    }

    @Test
    fun noSessionIsSessionExpired() = runTest {
        val server = StubServer()
        assertThrows<AuthError.SessionExpired> {
            makeRead(server, session = null).setSourceList(SubscriptionType.RSS, "feed-1", ContentList.FEED)
        }
        assertTrue(server.requests.isEmpty())
    }
}

@RunWith(AndroidJUnit4::class)
class ReadServiceAddingTests {
    @Test
    fun detectPostsURLWithTimeout() = runTest {
        val body = """{ "data": { "url": "https://example.com/rss", "type": "feed", "title": "Blog" } }"""
        val server = StubServer(json(200, body))
        val result = makeRead(server).detectURL("https://example.com/rss")

        assertEquals("POST", server.requests[0].method)
        assertEquals(listOf("/api/v1/content/detect"), server.paths)
        assertEquals(jsonObject("""{"url":"https://example.com/rss"}"""), server.requests[0].jsonBody)
        assertEquals(ReadService.DETECT_TIMEOUT.inWholeMilliseconds.toInt(), server.timeouts[0])
        assertEquals(DetectURLResponse("https://example.com/rss", URLType.FEED, "Blog"), result)
    }

    @Test
    fun detectFailureIsUnknown() = runTest {
        for (reply in listOf(json(500, AuthFixtures.errorBody("boom")), timedOut)) {
            val result = makeRead(StubServer(reply)).detectURL("https://example.com/x")
            assertEquals(DetectURLResponse("https://example.com/x", URLType.UNKNOWN), result)
        }
    }

    @Test
    fun discoverPostsURLWithTimeout() = runTest {
        val body = """{ "data": { "feeds": [{ "url": "https://example.com/feed.xml", "title": "" }] } }"""
        val server = StubServer(json(200, body))
        val feeds = makeRead(server).discoverFeed("https://example.com")

        assertEquals(listOf("/api/v1/content/discover-feed"), server.paths)
        assertEquals(jsonObject("""{"url":"https://example.com"}"""), server.requests[0].jsonBody)
        assertEquals(ReadService.DISCOVER_TIMEOUT.inWholeMilliseconds.toInt(), server.timeouts[0])
        assertEquals(listOf(DiscoveredFeed("https://example.com/feed.xml", "")), feeds)
    }

    @Test
    fun discoverFailureIsEmpty() = runTest {
        for (reply in listOf(json(400, AuthFixtures.errorBody("bad url")), timedOut)) {
            assertTrue(makeRead(StubServer(reply)).discoverFeed("https://example.com").isEmpty())
        }
    }
}

@RunWith(AndroidJUnit4::class)
class ReadServiceSubscriptionTests {
    @Test
    fun listAllSubscriptions() = runTest {
        val server = StubServer(json(200, Fixtures.subscriptions))
        val result = makeRead(server).listAllSubscriptions()

        assertEquals("GET", server.requests[0].method)
        assertEquals(listOf("$USER/subscriptions"), server.paths)
        assertEquals(listOf("sub-1", "sender-1"), result.subscriptions.map { it.id })
        assertEquals(listOf(SubscriptionType.EMAIL), result.failedSources)
    }

    @Test
    fun unsubscribeDeletesFeed() = runTest {
        val server = StubServer(json(200, """{ "data": { "success": true, "message": "unsubscribed" } }"""))
        makeRead(server).unsubscribeFromRSSFeed("feed-1")

        assertEquals("DELETE", server.requests[0].method)
        assertEquals(listOf("$USER/subscriptions/rss/feed-1"), server.paths)
    }

    @Test
    fun setSourceListPutsList() = runTest {
        val cases = listOf(
            Triple(SubscriptionType.RSS, "feed-1", ContentList.FEED),
            Triple(SubscriptionType.EMAIL, "sender-1", ContentList.READS),
        )
        for ((type, key, list) in cases) {
            val body = """{ "data": { "type": "${type.rawValue}", "key": "$key", "list": "${list.rawValue}" } }"""
            val server = StubServer(json(200, body))
            val result = makeRead(server).setSourceList(type, key, list)

            assertEquals("PUT", server.requests[0].method)
            assertEquals(listOf("$USER/subscriptions/${type.rawValue}/$key/list"), server.paths)
            assertEquals(jsonObject("""{"list":"${list.rawValue}"}"""), server.requests[0].jsonBody)
            assertEquals(list, result.list)
        }
    }

    @Test
    fun setSourceListThrowsServerMessage() = runTest {
        val read = makeRead(StubServer(json(404, AuthFixtures.errorBody("not subscribed"))))
        val error = assertThrows<HttpError> { read.setSourceList(SubscriptionType.RSS, "feed-1", ContentList.FEED) }
        assertEquals(HttpError(404, "not subscribed"), error)
    }

    @Test
    fun getOrCreateEmailAddress() = runTest {
        val server = StubServer(json(200, """{ "data": { "email_address": "abc@in.example.com" } }"""))
        val address = makeRead(server).getOrCreateEmailAddress()

        assertEquals("POST", server.requests[0].method)
        assertEquals(listOf("/api/v1/source/email/user/user-1/address"), server.paths)
        assertEquals("abc@in.example.com", address)
    }
}

@RunWith(AndroidJUnit4::class)
class ReadServiceFeedbackTests {
    @Test
    fun getUnwrapsReport() = runTest {
        val server = StubServer(json(200, Fixtures.feedback))
        val report = makeRead(server).getExtractionFeedback("content-1")

        assertEquals("GET", server.requests[0].method)
        assertEquals(listOf("$USER/content-1/feedback"), server.paths)
        assertEquals(
            listOf(ExtractionFeedbackCategory.BODY_MISSING_CONTENT, ExtractionFeedbackCategory.LEAD_IMAGE),
            report?.categories,
        )
    }

    @Test
    fun notFoundIsNoReport() = runTest {
        val server = StubServer(json(404, """{ "error": "not_found" }"""))
        assertNull(makeRead(server).getExtractionFeedback("content-1"))
    }

    @Test
    fun otherGetFailuresThrow() = runTest {
        val read = makeRead(StubServer(json(500, AuthFixtures.errorBody("boom"))))
        assertEquals(HttpError(500, "boom"), assertThrows<HttpError> { read.getExtractionFeedback("content-1") })
    }

    @Test
    fun submitPutsCategoriesAndComment() = runTest {
        val server = StubServer(json(200, Fixtures.feedback))
        val report = makeRead(server).submitExtractionFeedback(
            "content-1", ExtractionFeedbackRequest(listOf(ExtractionFeedbackCategory.IMAGES), comment = "broken"),
        )

        assertEquals("PUT", server.requests[0].method)
        assertEquals(listOf("$USER/content-1/feedback"), server.paths)
        assertEquals(jsonObject("""{"categories":["images"],"comment":"broken"}"""), server.requests[0].jsonBody)
        assertEquals("content-1", report.contentId)
    }

    @Test
    fun submitThrowsServerMessage() = runTest {
        val read = makeRead(StubServer(json(400, AuthFixtures.errorBody("bad category"))))
        val error = assertThrows<HttpError> {
            read.submitExtractionFeedback(
                "content-1", ExtractionFeedbackRequest(listOf(ExtractionFeedbackCategory.IMAGES)),
            )
        }
        assertEquals(HttpError(400, "bad category"), error)
    }
}

class SystemServiceTests {
    @Test
    fun returnsReportedVersion() = runTest {
        val server = StubServer(json(200, """{ "status": "ok", "version": "1.2.3" }"""))
        assertEquals("1.2.3", SystemService(server.client()).serverVersion())
        assertEquals(listOf("/health/live"), server.paths)
        assertNull(server.requests[0].bearer)
    }

    @Test
    fun noVersionIsNil() = runTest {
        val server = StubServer(json(200, """{ "status": "ok" }"""))
        assertNull(SystemService(server.client()).serverVersion())
    }

    @Test
    fun unreachableIsNetworkError() = runTest {
        assertThrows<NetworkError.Unreachable> { SystemService(StubServer(offline).client()).serverVersion() }
    }
}
