package com.cairnapp.cairnreader.features.addlink

import com.cairnapp.cairnreader.features.addlink.AddLinkModel.Mode
import com.cairnapp.cairnreader.models.AddURLRequest
import com.cairnapp.cairnreader.models.AddURLResponse
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.DetectURLResponse
import com.cairnapp.cairnreader.models.DiscoveredFeed
import com.cairnapp.cairnreader.models.FeedSubscription
import com.cairnapp.cairnreader.models.HttpError
import com.cairnapp.cairnreader.models.NetworkError
import com.cairnapp.cairnreader.models.SocialIdentity
import com.cairnapp.cairnreader.models.URLType
import com.cairnapp.cairnreader.models.UserContentResponse
import com.cairnapp.cairnreader.services.HTTPClient
import com.cairnapp.cairnreader.services.Page
import com.cairnapp.cairnreader.support.MainDispatcherRule
import com.cairnapp.cairnreader.support.SyncFixtures
import com.cairnapp.cairnreader.support.date
import com.cairnapp.cairnreader.support.eventually
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

private fun detection(url: String, type: URLType, title: String? = null) = DetectURLResponse(url, type, title)

private val aliceDetection = DetectURLResponse(
    "https://mastodon.social/@alice.rss", URLType.FEED, "Alice",
    SocialIdentity("mastodon", "@alice@mastodon.social"),
)

private fun feedResponse(list: ContentList) = AddURLResponse.Feed(
    feedId = "f1",
    subscription = FeedSubscription(
        id = "s1", userId = "u", feedId = "f1", feedUrl = "https://example.com/rss", title = "Example", list = list,
        subscribedAt = date(0),
    ),
)

private fun pageResponse(): AddURLResponse {
    val page = HTTPClient.json.decodeFromString<Page<UserContentResponse>>(SyncFixtures.readsPage(listOf("a")))
    return AddURLResponse.Page(page.data[0])
}

/** A response the test answers later (or never). */
private class Pending<Value> {
    private val answer = CompletableDeferred<Value>()
    var isWaiting = false
        private set

    suspend fun wait(): Value {
        isWaiting = true
        return answer.await()
    }

    fun resolve(value: Value) {
        answer.complete(value)
    }
}

/** The requests a model makes, answered by [detect], [discover] and [add]. */
private class Source {
    val detected = mutableListOf<String>()
    val discovered = mutableListOf<String>()
    val added = mutableListOf<AddURLRequest>()
    var detect: suspend (String) -> DetectURLResponse = { detection(it, URLType.PAGE) }
    var discover: suspend (String) -> List<DiscoveredFeed> = { emptyList() }
    var add: suspend (AddURLRequest) -> AddURLResponse = { pageResponse() }

    fun model(mode: Mode = Mode.LINK) = AddLinkModel(
        mode,
        detect = {
            detected += it
            detect(it)
        },
        discover = {
            discovered += it
            discover(it)
        },
        add = {
            added += it
            add(it)
        },
        debounce = 20.milliseconds,
    )
}

/** Sets the URL and waits for its detection to finish. */
private suspend fun enter(url: String, model: AddLinkModel) {
    model.url = url
    eventually { !model.isDetecting }
}

class AddLinkModelTests {
    @get:Rule
    val main = MainDispatcherRule()

    private val source = Source()

    // region Detection

    @Test
    fun detectionIsDebouncedToTheLastEdit() = runTest {
        val model = source.model()

        model.url = "https://example.com/a"
        model.url = "https://example.com/ab"
        model.url = "https://example.com/abc"
        assertTrue(model.isDetecting)
        assertEquals("Detecting…", model.addTitle)
        eventually { !model.isDetecting }

        assertEquals(listOf("https://example.com/abc"), source.detected)
        assertEquals("Article", model.summary)
    }

    @Test
    fun aSupersededDetectionIsNotApplied() = runTest {
        val pending = Pending<DetectURLResponse>()
        source.detect = { if (it.endsWith("/rss")) pending.wait() else detection(it, URLType.PAGE) }
        val model = source.model()

        model.url = "https://example.com/rss"
        eventually { pending.isWaiting }
        enter("https://example.com/post", model)
        pending.resolve(detection("https://example.com/rss", URLType.FEED))
        delay(50.milliseconds)

        assertFalse(model.isFeed)
        assertEquals("https://example.com/post", model.detection?.url)
    }

    @Test
    fun aURLWithoutASchemeIsDetectedAsHTTPS() = runTest {
        enter("  example.com/post ", source.model())
        assertEquals(listOf("https://example.com/post"), source.detected)
    }

    @Test
    fun aFailedDetectionIsUnknownAndStillAdds() = runTest {
        source.detect = { throw IOException() }
        val model = source.model()
        enter("https://example.com", model)

        assertEquals(URLType.UNKNOWN, model.detection?.type)
        assertTrue(model.canAdd)
        model.addURL()
        assertEquals(URLType.UNKNOWN, source.added.first().type)
        assertNull(source.added.first().list)
    }

    // endregion
    // region Dismissal

    @Test
    fun closingIsAllowedWhileADetectionIsInFlight() = runTest {
        val pending = Pending<DetectURLResponse>()
        source.detect = { pending.wait() }
        val model = source.model()

        model.url = "https://example.com"
        eventually { pending.isWaiting }
        assertTrue(model.canDismiss)

        model.close()
        assertFalse(model.isDetecting)
        pending.resolve(detection("https://example.com", URLType.FEED))
        delay(50.milliseconds)
        assertNull(model.detection)
    }

    @Test
    fun closingIsBlockedWhileAnAddIsInFlight() = runTest {
        val pending = Pending<AddURLResponse>()
        source.add = { pending.wait() }
        val model = source.model()
        enter("https://example.com", model)

        val adding = launch { model.addURL() }
        eventually { pending.isWaiting }
        assertTrue(model.isAdding)
        assertFalse(model.canDismiss)
        assertEquals("Adding…", model.addTitle)

        pending.resolve(pageResponse())
        adding.join()
        assertTrue(model.canDismiss)
    }

    @Test
    fun aDiscoveryThatLandsAfterCloseOffersNoChoices() = runTest {
        val pending = Pending<List<DiscoveredFeed>>()
        source.discover = { pending.wait() }
        val model = source.model()
        enter("https://example.com", model)

        val finding = launch { model.findFeed() }
        eventually { pending.isWaiting }
        assertTrue(model.canDismiss)
        model.close()

        pending.resolve(
            listOf(
                DiscoveredFeed("https://example.com/feed1", "Feed 1"),
                DiscoveredFeed("https://example.com/feed2", "Feed 2"),
            ),
        )
        finding.join()
        assertNull(model.feedChoices)
        assertEquals("https://example.com", model.url)
    }

    // endregion
    // region Feed/Reads choice

    @Test
    fun aNewFeedSubscriptionDefaultsToReads() = runTest {
        source.detect = { detection(it, URLType.FEED, "Example") }
        source.add = { feedResponse(ContentList.READS) }
        val model = source.model()
        enter("https://example.com/rss", model)
        assertEquals("Add Feed", model.addTitle)

        model.addURL()

        assertEquals(
            AddURLRequest("https://example.com/rss", URLType.FEED, "Example", ContentList.READS), source.added.first(),
        )
        assertEquals("Subscribed to Example. New items will appear in Reads.", model.successMessage)
    }

    @Test
    fun subscribesToFeedWhenTheUserPicksFeedAndSaysWhereItemsLand() = runTest {
        source.detect = { detection(it, URLType.FEED, "Example") }
        source.add = { feedResponse(ContentList.FEED) }
        val model = source.model()
        enter("https://example.com/rss", model)

        model.list = ContentList.FEED
        model.addURL()

        assertEquals(URLType.FEED, source.added.first().type)
        assertEquals(ContentList.FEED, source.added.first().list)
        assertEquals("Subscribed to Example. New items will appear in Feed.", model.successMessage)
    }

    @Test
    fun aStaleFeedDetectionIsDroppedAndAddIsIgnoredUntilTheNewURLIsDetected() = runTest {
        val pending = Pending<DetectURLResponse>()
        source.detect = { if (it.endsWith("/rss")) detection(it, URLType.FEED, "Example") else pending.wait() }
        val model = source.model()
        enter("https://example.com/rss", model)
        assertTrue(model.isFeed)

        // Edit to a different URL: the feed result and its Feed/Reads choice go away.
        model.url = "https://example.com/post"
        assertFalse(model.isFeed)
        assertNotEquals("Add Feed", model.addTitle)

        // Adding now would drop type and list for lack of a detection, so it is ignored.
        model.submit()
        assertTrue(source.added.isEmpty())

        // Once the new URL is detected (as a page), Add goes out without a list.
        eventually { pending.isWaiting }
        pending.resolve(detection("https://example.com/post", URLType.PAGE))
        eventually { !model.isDetecting }
        model.submit()
        assertEquals(1, source.added.size)
        assertEquals(URLType.PAGE, source.added.first().type)
        assertNull(source.added.first().list)
    }

    @Test
    fun doesNotStayDetectingWhenTheURLBecomesInvalidMidDetection() = runTest {
        val pending = Pending<DetectURLResponse>()
        source.detect = { pending.wait() }
        val model = source.model()
        model.url = "https://example.com/post"
        eventually { pending.isWaiting }

        // The URL becomes invalid while that detection is still in flight.
        model.url = "not a url"
        assertFalse(model.isDetecting)
        model.submit()

        assertEquals("Please enter a valid URL", model.error)
        assertTrue(source.added.isEmpty())
    }

    @Test
    fun aPageOffersNoChoiceAndSendsNoList() = runTest {
        val model = source.model()
        enter("https://example.com/post", model)

        assertFalse(model.isFeed)
        assertEquals("Add", model.addTitle)
        model.addURL()

        assertNull(source.added.first().list)
        assertEquals("Article added to reading list", model.successMessage)
    }

    // endregion
    // region Feed mode

    @Test
    fun feedModeOffersTheChoiceForADetectedFeed() = runTest {
        source.detect = { detection(it, URLType.FEED, "Example") }
        val model = source.model(Mode.FEED)
        enter("https://example.com/rss", model)

        assertTrue(model.isFeed)
        assertTrue(model.showsAdd)
        assertFalse(model.showsFindFeed)
        assertEquals(ContentList.READS, model.list)
        assertEquals("Add Feed", model.addTitle)
    }

    @Test
    fun feedModeNeverSavesAPageAndReturnRunsFindFeed() = runTest {
        source.discover = { listOf(DiscoveredFeed("https://example.com/rss", "Example")) }
        val model = source.model(Mode.FEED)
        enter("https://example.com", model)

        assertFalse(model.showsAdd)
        assertTrue(model.showsFindFeed)
        model.addURL()
        assertTrue(source.added.isEmpty())

        model.submit()
        assertEquals(listOf("https://example.com"), source.discovered)
        assertTrue(source.added.isEmpty())
    }

    @Test
    fun feedModeRunsFindFeedOnReturnWhileDetectionIsInFlight() = runTest {
        val pending = Pending<DetectURLResponse>()
        source.detect = { pending.wait() }
        val model = source.model(Mode.FEED)
        model.url = "https://example.com"
        eventually { pending.isWaiting }

        assertFalse(model.showsAdd)
        model.submit()
        assertEquals(listOf("https://example.com"), source.discovered)
    }

    // endregion
    // region Find feed

    @Test
    fun oneFoundFeedReplacesTheURLAndIsDetectedAsAFeed() = runTest {
        source.detect =
            { if (it.endsWith("/rss")) detection(it, URLType.FEED, "Example") else detection(it, URLType.PAGE) }
        source.discover = { listOf(DiscoveredFeed("https://example.com/rss", "Example")) }
        val model = source.model()
        enter("https://example.com", model)

        model.findFeed()
        assertEquals("https://example.com/rss", model.url)
        eventually { !model.isDetecting }
        assertTrue(model.isFeed)
        assertEquals("RSS feed: Example", model.summary)
    }

    @Test
    fun aDiscoveryForAURLSinceEditedIsDropped() = runTest {
        val pending = Pending<List<DiscoveredFeed>>()
        source.discover = { pending.wait() }
        val model = source.model()
        enter("https://example.com", model)

        val finding = launch { model.findFeed() }
        eventually { pending.isWaiting }
        model.url = "https://example.org"

        pending.resolve(listOf(DiscoveredFeed("https://example.com/rss", "Example")))
        finding.join()
        assertEquals("https://example.org", model.url)
        assertNull(model.feedChoices)
        assertNull(model.error)
        assertFalse(model.isDiscovering)
    }

    @Test
    fun severalFoundFeedsAreOfferedToPickFrom() = runTest {
        val feeds = listOf(
            DiscoveredFeed("https://example.com/feed1", "Feed 1"), DiscoveredFeed("https://example.com/feed2", ""),
        )
        source.discover = { feeds }
        val model = source.model()
        enter("https://example.com", model)

        model.findFeed()
        assertEquals(feeds, model.feedChoices)
        assertEquals("https://example.com", model.url)
    }

    @Test
    fun noFoundFeedIsAnError() = runTest {
        val model = source.model()
        enter("https://example.com", model)

        model.findFeed()
        assertEquals("No RSS feed found for this site", model.error)
        assertFalse(model.isDiscovering)

        // Editing the URL clears it.
        model.url = "https://example.org"
        assertNull(model.error)
    }

    // endregion
    // region Errors

    @Test
    fun aFailedAddShowsTheRNWording() = runTest {
        val cases = listOf(
            "Already subscribed to this feed" to "Already subscribed to this feed",
            "user is already subscribed to this feed" to "Already subscribed to this feed",
            "Failed to subscribe to feed" to "Failed to subscribe to feed",
            "Failed to add content to user: boom" to "Failed to add article",
            "Invalid feed URL" to "Invalid feed URL",
        )
        for ((server, shown) in cases) {
            source.add = { throw HttpError(409, server) }
            val model = source.model()
            enter("https://example.com", model)

            model.addURL()
            assertEquals(shown, model.error)
            assertNull(model.successMessage)
            assertFalse(model.isAdding)
        }
    }

    @Test
    fun anUnreachableServerShowsTheNetworkMessage() = runTest {
        source.add = { throw NetworkError.Unreachable() }
        val model = source.model()
        enter("https://example.com", model)

        model.addURL()
        assertEquals("Unable to reach the server. Please try again later.", model.error)
    }

    // endregion
    // region Social handles

    @Test
    fun aHandleIsDetectedAsTypedAndAddsItsResolvedFeedToFeed() = runTest {
        source.detect = { aliceDetection }
        source.add = { feedResponse(ContentList.FEED) }
        val model = source.model(Mode.FEED)
        enter(" @alice@mastodon.social ", model)

        assertEquals(listOf("@alice@mastodon.social"), source.detected)
        assertEquals(ContentList.FEED, model.list)
        assertTrue(model.showsAdd)
        assertFalse(model.showsFindFeed)

        model.addURL()
        assertEquals("https://mastodon.social/@alice.rss", source.added.first().url)
        assertEquals(ContentList.FEED, source.added.first().list)
    }

    @Test
    fun aHandleThatResolvesToNothingIsRefused() = runTest {
        source.detect = { detection(it, URLType.UNKNOWN) }
        val model = source.model(Mode.FEED)
        enter("@nobody.bsky.social", model)

        assertTrue(model.showsAdd)
        assertFalse(model.showsFindFeed)
        model.addURL()
        assertEquals("Couldn't find that account", model.error)
        assertTrue(source.added.isEmpty())
    }

    @Test
    fun anOrdinaryFeedKeepsReadsAfterASocialOne() = runTest {
        source.detect = { if (it.startsWith("@")) aliceDetection else detection(it, URLType.FEED) }
        val model = source.model(Mode.FEED)
        enter("@alice@mastodon.social", model)
        assertEquals(ContentList.FEED, model.list)

        enter("https://example.com/rss", model)
        assertEquals(ContentList.READS, model.list)
    }

    @Test
    fun recognisesSocialHandles() {
        val cases = mapOf(
            "@alice@mastodon.social" to true, "alice@mastodon.social" to true, "@alice.bsky.social" to true,
            "@alice.com" to true, "https://mastodon.social/@alice" to false, "example.com" to false, "@alice" to false,
        )
        assertEquals(cases, cases.mapValues { (text, _) -> AddLinkModel.isSocialHandle(text) })
    }

    @Test
    fun anInvalidURLIsNotSentToFindFeed() = runTest {
        val model = source.model()
        model.url = "not a url"

        model.findFeed()
        assertEquals("Please enter a valid URL", model.error)
        assertTrue(source.discovered.isEmpty())
        assertTrue(source.detected.isEmpty())
    }

    // endregion
}
