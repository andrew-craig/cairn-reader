package com.cairnapp.cairnreader.features.subscriptions

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.features.addlink.AddLinkModel
import com.cairnapp.cairnreader.features.subscriptions.SubscriptionListModel.Kind
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.services.ReadService
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.Fixtures
import com.cairnapp.cairnreader.support.MainDispatcherRule
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.eventually
import com.cairnapp.cairnreader.support.jsonBody
import com.cairnapp.cairnreader.support.jsonObject
import com.cairnapp.cairnreader.support.makeAuth
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SubscriptionListModelTests {
    @get:Rule
    val main = MainDispatcherRule()

    private val goBlog = """
        { "id": "sub-rss", "type": "rss", "title": "Go Blog", "subscribed_at": "2025-01-01T00:00:00Z", "list": "reads",
          "rss_data": { "feed_id": "feed-1", "feed_url": "https://go.dev/feed" } }
    """
    private val goBlogInFeed = goBlog.replace(""""list": "reads"""", """"list": "feed"""")
    private val rustBlog = """
        { "id": "sub-rust", "type": "rss", "title": "Rust Blog", "subscribed_at": "2025-01-01T00:00:00Z",
          "list": "reads", "rss_data": { "feed_id": "feed-2", "feed_url": "https://blog.rust-lang.org/feed.xml" } }
    """
    private val weeklyLetter = """
        { "id": "sender-1", "type": "email", "title": "Weekly Letter", "subscribed_at": "2025-01-01T00:00:00Z",
          "list": "reads", "email_data": { "email_address": "letter@example.com" } }
    """

    /** A social account's feed: an RSS subscription tagged with the account. */
    private val alice = """
        { "id": "sub-social", "type": "rss", "title": "Alice", "subscribed_at": "2025-01-01T00:00:00Z", "list": "feed",
          "rss_data": { "feed_id": "feed-3", "feed_url": "https://mastodon.social/@alice.rss",
                        "social": { "platform": "mastodon", "handle": "@alice@mastodon.social" } } }
    """

    /** An RSS row without its feed: the list endpoint cannot route it. */
    private val unroutable = """
        { "id": "sub-x", "type": "rss", "title": "Some Account", "subscribed_at": "2025-01-01T00:00:00Z",
          "list": "reads" }
    """

    private val ok = StubServer.json(200, """{ "data": { "type": "rss", "key": "k", "list": "feed" } }""")
    private val serverError = StubServer.json(500, AuthFixtures.errorBody("boom"))

    private fun subscriptions(vararg items: String) = StubServer.json(
        200,
        """
        { "data": { "subscriptions": [${items.joinToString(",")}], "total_count": ${items.size},
                    "failed_sources": [] } }
        """,
    )

    /** Answers the list with [list], and every other request with [other]. */
    private fun makeServer(list: StubServer.Reply, other: (Request) -> StubServer.Reply = { ok }) =
        StubServer { if (it.method == "GET" && it.url.encodedPath.endsWith("/subscriptions")) list else other(it) }

    private fun makeRead(server: StubServer) = ReadService(makeAuth(server), AuthFixtures.user.id)

    private suspend fun loaded(server: StubServer, kind: Kind = Kind.RSS) =
        SubscriptionListModel(makeRead(server), kind).also { it.load() }

    private val StubServer.writes: List<Request> get() = requests.filter { it.method != "GET" }

    private val SubscriptionListModel.titles: List<String> get() = subscriptions.map { it.title }

    @Test
    fun showsEachSourcesListAndTheRoutingNote() = runTest {
        val model = loaded(makeServer(subscriptions(goBlogInFeed, rustBlog)))

        assertEquals(listOf(ContentList.FEED, ContentList.READS), model.subscriptions.map { it.list })
        assertTrue(model.isRoutable)
        assertFalse(model.isLoading)
    }

    /** The RSS and Newsletters screens' filters and subtitles. */
    @Test
    fun filtersByType() = runTest {
        val server = makeServer(subscriptions(goBlog, weeklyLetter))

        val rss = loaded(server, Kind.RSS)
        assertEquals(listOf("Go Blog"), rss.titles)
        assertEquals("https://go.dev/feed", rss.subtitle(rss.subscriptions[0]))

        val newsletters = loaded(server, Kind.NEWSLETTERS)
        assertEquals(listOf("Weekly Letter"), newsletters.titles)
        assertEquals("letter@example.com", newsletters.subtitle(newsletters.subscriptions[0]))
    }

    /**
     * Social lists the social accounts' feeds by handle; RSS leaves them out. Both route and unsubscribe
     * by feed id.
     */
    @Test
    fun splitsSocialAccountsFromRSS() = runTest {
        val server = makeServer(subscriptions(goBlog, alice, weeklyLetter))

        assertEquals(listOf("Go Blog"), loaded(server, Kind.RSS).titles)

        val social = loaded(server, Kind.SOCIAL)
        assertEquals(listOf("Alice"), social.titles)
        assertEquals("@alice@mastodon.social", social.subtitle(social.subscriptions[0]))
        assertEquals("feed-3", SubscriptionListModel.route(social.subscriptions[0])?.key)
        assertTrue(SubscriptionListModel.canUnsubscribe(social.subscriptions[0]))
    }

    @Test
    fun routesAnRSSFeedByFeedIDAndReflectsTheChangeAtOnce() = runTest {
        val gate = CountDownLatch(1)
        val server = makeServer(subscriptions(goBlog)) {
            gate.await()
            ok
        }
        val model = loaded(server)

        val change = launch { model.setList(ContentList.FEED, model.subscriptions[0]) }
        eventually { server.writes.isNotEmpty() }
        assertEquals(ContentList.FEED, model.subscriptions[0].list)
        gate.countDown()
        change.join()

        assertEquals(ContentList.FEED, model.subscriptions[0].list)
        assertEquals(
            listOf("/api/v1/content/user/user-1/subscriptions/rss/feed-1/list"),
            server.writes.map { it.url.encodedPath },
        )
        assertEquals("PUT", server.writes[0].method)
        assertEquals(jsonObject("""{ "list": "feed" }"""), server.writes[0].jsonBody)
        assertNull(model.errorMessage)
    }

    @Test
    fun routesAnEmailSenderBySubscriptionID() = runTest {
        val server = makeServer(subscriptions(weeklyLetter))
        val model = loaded(server, Kind.NEWSLETTERS)

        model.setList(ContentList.FEED, model.subscriptions[0])

        assertEquals(
            listOf("/api/v1/content/user/user-1/subscriptions/email/sender-1/list"),
            server.writes.map { it.url.encodedPath },
        )
        assertEquals(jsonObject("""{ "list": "feed" }"""), server.writes[0].jsonBody)
    }

    @Test
    fun pickingTheCurrentListDoesNothing() = runTest {
        val server = makeServer(subscriptions(goBlog))
        val model = loaded(server)

        model.setList(ContentList.READS, model.subscriptions[0])

        assertTrue(server.writes.isEmpty())
    }

    @Test
    fun rollsBackAndAlertsWhenTheUpdateFails() = runTest {
        val model = loaded(makeServer(subscriptions(goBlog)) { serverError })

        model.setList(ContentList.FEED, model.subscriptions[0])

        assertEquals(ContentList.READS, model.subscriptions[0].list)
        assertEquals("Failed to update. Please try again.", model.errorMessage)
    }

    @Test
    fun offersNoChoiceForASourceThatCannotBeRouted() = runTest {
        val server = makeServer(subscriptions(unroutable))
        val model = loaded(server)

        assertNull(SubscriptionListModel.route(model.subscriptions[0]))
        assertFalse(model.isRoutable)
        model.setList(ContentList.FEED, model.subscriptions[0])
        assertTrue(server.writes.isEmpty())
    }

    /** The add-link sheet in feed mode on the same `ReadService`, then its `onAdded` reload. */
    @Test
    fun addingAFeedSubscribesToTheChosenListAndReloads() = runTest {
        val listed = AtomicInteger()
        val server = StubServer { request ->
            when {
                request.method == "GET" ->
                    if (listed.incrementAndGet() == 1) subscriptions() else subscriptions(goBlogInFeed)
                request.url.encodedPath == "/api/v1/content/detect" -> StubServer.json(
                    200, """{ "data": { "url": "https://go.dev/feed", "type": "feed", "title": "Go Blog" } }""",
                )
                else -> StubServer.json(200, Fixtures.addFeed)
            }
        }
        val read = makeRead(server)
        val model = SubscriptionListModel(read, Kind.RSS)
        model.load()
        assertTrue(model.subscriptions.isEmpty())

        val sheet = AddLinkModel(read, AddLinkModel.Mode.FEED)
        sheet.url = "https://go.dev/feed"
        eventually { sheet.isFeed && !sheet.isDetecting }
        sheet.list = ContentList.FEED
        sheet.addURL()
        assertNotNull(sheet.successMessage)
        model.load()

        val add = server.requests.first { it.method == "POST" && it.url.encodedPath == "/api/v1/content/user/user-1" }
        assertEquals(JsonPrimitive("https://go.dev/feed"), add.jsonBody["url"])
        assertEquals(JsonPrimitive("feed"), add.jsonBody["type"])
        assertEquals(JsonPrimitive("feed"), add.jsonBody["list"])
        assertEquals(listOf("Go Blog"), model.titles)
        assertEquals(2, listed.get())
    }

    @Test
    fun unsubscribeRemovesTheFeed() = runTest {
        val server = makeServer(subscriptions(goBlog, rustBlog))
        val model = loaded(server)

        model.unsubscribe(model.subscriptions[0])

        assertEquals(listOf("Rust Blog"), model.titles)
        assertEquals(listOf("DELETE"), server.writes.map { it.method })
        assertEquals(
            listOf("/api/v1/content/user/user-1/subscriptions/rss/feed-1"),
            server.writes.map { it.url.encodedPath },
        )
        assertNull(model.errorMessage)
    }

    @Test
    fun aFailedUnsubscribePutsTheFeedBackAndAlerts() = runTest {
        val model = loaded(makeServer(subscriptions(goBlog, rustBlog)) { serverError })

        model.unsubscribe(model.subscriptions[0])

        assertEquals(listOf("Go Blog", "Rust Blog"), model.titles)
        assertEquals("Failed to unsubscribe. Please try again.", model.errorMessage)
    }

    /** Only RSS feeds offer the unsubscribe action. */
    @Test
    fun newslettersCannotBeUnsubscribed() = runTest {
        val server = makeServer(subscriptions(goBlog, weeklyLetter))
        val rss = loaded(server, Kind.RSS)
        val newsletters = loaded(server, Kind.NEWSLETTERS)

        assertTrue(SubscriptionListModel.canUnsubscribe(rss.subscriptions[0]))
        assertFalse(SubscriptionListModel.canUnsubscribe(newsletters.subscriptions[0]))
        newsletters.unsubscribe(newsletters.subscriptions[0])
        assertTrue(server.writes.isEmpty())
        assertEquals(1, newsletters.subscriptions.size)
    }

    @Test
    fun aFailedLoadAlertsAndShowsTheEmptyList() = runTest {
        val model = loaded(makeServer(serverError))

        assertTrue(model.subscriptions.isEmpty())
        assertFalse(model.isLoading)
        assertEquals("Failed to load subscriptions. Please try again.", model.errorMessage)
    }

    @Test
    fun loadsTheNewsletterAddressOnce() = runTest {
        val server = StubServer(StubServer.json(200, """{ "data": { "email_address": "abc@in.example.com" } }"""))
        val model = SubscriptionListModel(makeRead(server), Kind.NEWSLETTERS)

        model.loadEmailAddress()
        model.loadEmailAddress()

        assertEquals("abc@in.example.com", model.emailAddress)
        assertNull(model.emailAddressError)
        assertEquals(listOf("/api/v1/source/email/user/user-1/address"), server.paths)
    }

    @Test
    fun aFailedNewsletterAddressSaysSo() = runTest {
        val model = SubscriptionListModel(makeRead(StubServer(serverError)), Kind.NEWSLETTERS)

        model.loadEmailAddress()

        assertNull(model.emailAddress)
        assertEquals("Unable to load address", model.emailAddressError)
    }
}
