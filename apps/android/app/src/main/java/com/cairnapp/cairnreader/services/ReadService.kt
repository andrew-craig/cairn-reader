package com.cairnapp.cairnreader.services

import com.cairnapp.cairnreader.models.AddURLRequest
import com.cairnapp.cairnreader.models.AddURLResponse
import com.cairnapp.cairnreader.models.ContentCountResponse
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.ContentStatus
import com.cairnapp.cairnreader.models.DetectURLResponse
import com.cairnapp.cairnreader.models.DiscoverFeedResponse
import com.cairnapp.cairnreader.models.DiscoveredFeed
import com.cairnapp.cairnreader.models.EmailAddressResponse
import com.cairnapp.cairnreader.models.ExtractionFeedbackRequest
import com.cairnapp.cairnreader.models.ExtractionFeedbackResponse
import com.cairnapp.cairnreader.models.HttpError
import com.cairnapp.cairnreader.models.SetSourceListRequest
import com.cairnapp.cairnreader.models.SetSourceListResponse
import com.cairnapp.cairnreader.models.SubscriptionType
import com.cairnapp.cairnreader.models.URLType
import com.cairnapp.cairnreader.models.UnifiedSubscriptionsResponse
import com.cairnapp.cairnreader.models.UpdateUserContentRequest
import com.cairnapp.cairnreader.models.UserContentResponse
import com.cairnapp.cairnreader.services.HTTPRequest.Method
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer

/**
 * The read service's user endpoints (content, subscriptions, extraction feedback) and the email
 * address endpoint, sent through [AuthService] for one user (bound at construction, owned by that
 * user's `UserSession`). Errors pass through unchanged: `NetworkError` when the server could not be
 * reached, [HttpError] for its answer, `AuthError.SessionExpired` when there is no session.
 */
class ReadService(private val auth: AuthService, private val userID: String) {
    // region Contents

    /** One page of the user's items, newest first. Pass the previous page's `cursor` for the next. */
    suspend fun listUserContents(
        list: ContentList? = null, status: ContentStatus? = null, isFavorite: Boolean? = null, limit: Int? = null,
        cursor: String? = null,
    ): Page<UserContentResponse> {
        val query = filters(list, status, isFavorite) + paging(limit, cursor)
        return auth.authorizedRequestWithRetry(HTTPRequest(Method.GET, userPath(), query), serializer())
    }

    /** How many items match the filters, without paging through them. */
    suspend fun countUserContents(
        list: ContentList? = null, status: ContentStatus? = null, isFavorite: Boolean? = null,
    ): Int {
        val request = HTTPRequest(Method.GET, userPath("count"), filters(list, status, isFavorite))
        return auth.authorizedRequestWithRetry(request, serializer<Envelope<ContentCountResponse>>()).data.count
    }

    suspend fun searchUserContents(
        text: String, list: ContentList? = null, limit: Int? = null, cursor: String? = null,
    ): Page<UserContentResponse> {
        val query = listOf("q" to text) + filters(list) + paging(limit, cursor)
        return auth.authorizedRequestWithRetry(HTTPRequest(Method.GET, userPath("search"), query), serializer())
    }

    /** The item with the article body (`content.cleanedHtml`). */
    suspend fun getContentById(contentID: String): UserContentResponse {
        val request = HTTPRequest(Method.GET, userPath(contentID))
        return auth.authorizedRequest(request, serializer<Envelope<UserContentResponse>>()).data
    }

    /** Saves a page or subscribes to a feed. Also how a link tapped in an article is saved. */
    suspend fun addURL(body: AddURLRequest): AddURLResponse {
        val request = HTTPRequest(Method.POST, userPath(), body = HTTPClient.encode(body))
        return auth.authorizedRequest(request, serializer<Envelope<AddURLResponse>>()).data
    }

    suspend fun updateUserContent(contentID: String, update: UpdateUserContentRequest): UserContentResponse {
        val request = HTTPRequest(Method.PATCH, userPath(contentID), body = HTTPClient.encode(update))
        return auth.authorizedRequest(request, serializer<Envelope<UserContentResponse>>()).data
    }

    /** Saves a Feed item to Reads. The backend re-stamps `addedAt`, so it lands at the top. */
    suspend fun moveToReads(contentID: String): UserContentResponse =
        updateUserContent(contentID, UpdateUserContentRequest(list = ContentList.READS))

    // endregion
    // region Adding

    /**
     * Whether [url] is a feed or a page. Never throws but for cancellation: a failure or a timeout
     * answers [URLType.UNKNOWN], and the caller asks the user.
     */
    suspend fun detectURL(url: String): DetectURLResponse {
        val request = HTTPRequest(
            Method.POST, "/api/v1/content/detect", body = HTTPClient.encode(URLBody(url)), timeout = DETECT_TIMEOUT,
        )
        return try {
            auth.authorizedRequest(request, serializer<Envelope<DetectURLResponse>>()).data
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            DetectURLResponse(url, URLType.UNKNOWN)
        }
    }

    /**
     * Feeds advertised by the page at [url]. Never throws but for cancellation: a failure or a
     * timeout answers no feeds.
     */
    suspend fun discoverFeed(url: String): List<DiscoveredFeed> {
        val request = HTTPRequest(
            Method.POST, "/api/v1/content/discover-feed", body = HTTPClient.encode(URLBody(url)),
            timeout = DISCOVER_TIMEOUT,
        )
        return try {
            auth.authorizedRequest(request, serializer<Envelope<DiscoverFeedResponse>>()).data.feeds
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    // endregion
    // region Subscriptions

    /** RSS and email subscriptions together, each with the list its new items go to. */
    suspend fun listAllSubscriptions(): UnifiedSubscriptionsResponse {
        val request = HTTPRequest(Method.GET, userPath("subscriptions"))
        return auth.authorizedRequestWithRetry(request, serializer<Envelope<UnifiedSubscriptionsResponse>>()).data
    }

    /** Stops future deliveries from the feed; items already in the user's lists stay. */
    suspend fun unsubscribeFromRSSFeed(feedID: String) =
        auth.authorizedRequest(HTTPRequest(Method.DELETE, userPath("subscriptions/rss/$feedID")))

    /**
     * Chooses where a source's new items land. [key] is the feed ID for `RSS` and the subscription
     * (sender) ID for `EMAIL`. Items already delivered stay where they are.
     */
    suspend fun setSourceList(type: SubscriptionType, key: String, list: ContentList): SetSourceListResponse {
        val path = userPath("subscriptions/${type.rawValue}/$key/list")
        val request = HTTPRequest(Method.PUT, path, body = HTTPClient.encode(SetSourceListRequest(list)))
        return auth.authorizedRequest(request, serializer<Envelope<SetSourceListResponse>>()).data
    }

    /** The user's newsletter address, created on first request. */
    suspend fun getOrCreateEmailAddress(): String {
        val request = HTTPRequest(Method.POST, "/api/v1/source/email/user/$userID/address")
        return auth.authorizedRequest(request, serializer<Envelope<EmailAddressResponse>>()).data.emailAddress
    }

    // endregion
    // region Extraction feedback

    /** The user's report on the item, or null when there is none. */
    suspend fun getExtractionFeedback(contentID: String): ExtractionFeedbackResponse? {
        val request = HTTPRequest(Method.GET, userPath("$contentID/feedback"))
        return try {
            auth.authorizedRequest(request, serializer<Envelope<ExtractionFeedbackResponse>>()).data
        } catch (e: HttpError) {
            if (e.status == 404) null else throw e
        }
    }

    /** Reports a bad extraction; resubmitting replaces the earlier report. Online only. */
    suspend fun submitExtractionFeedback(
        contentID: String, feedback: ExtractionFeedbackRequest,
    ): ExtractionFeedbackResponse {
        val request = HTTPRequest(Method.PUT, userPath("$contentID/feedback"), body = HTTPClient.encode(feedback))
        return auth.authorizedRequest(request, serializer<Envelope<ExtractionFeedbackResponse>>()).data
    }

    // endregion

    @Serializable
    private data class URLBody(val url: String)

    /** `/api/v1/content/user/{userID}`, followed by [suffix] when given. */
    private fun userPath(suffix: String? = null): String {
        val base = "/api/v1/content/user/$userID"
        return if (suffix == null) base else "$base/$suffix"
    }

    private fun filters(
        list: ContentList?, status: ContentStatus? = null, isFavorite: Boolean? = null,
    ): List<Pair<String, String>> = listOfNotNull(
        status?.let { "status" to it.rawValue },
        list?.let { "list" to it.rawValue },
        isFavorite?.let { "is_favorite" to it.toString() },
    )

    private fun paging(limit: Int?, cursor: String?): List<Pair<String, String>> =
        listOfNotNull(limit?.let { "limit" to it.toString() }, cursor?.let { "cursor" to it })

    companion object {
        /** Idle timeouts for detection and discovery (discovery matches the backend's own timeout). */
        val DETECT_TIMEOUT = 10.seconds
        val DISCOVER_TIMEOUT = 15.seconds
    }
}
