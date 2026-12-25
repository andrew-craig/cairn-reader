package com.cairnapp.cairnreader.models

import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Read service wire types (services/read/content/api/openapi.yaml). Keys are snake_case on the wire
// and converted by HTTPClient.json, so `cleaned_html` is `cleanedHtml` here. An unknown enum value
// fails the decoding, as on iOS; an unknown key is ignored.

/** Which list an item lives in: the skimmable Feed, or Reads (read or triage). */
@Serializable
enum class ContentList(val rawValue: String) {
    @SerialName("feed") FEED("feed"),
    @SerialName("reads") READS("reads"),
}

@Serializable
enum class ContentStatus(val rawValue: String) {
    @SerialName("unread") UNREAD("unread"),
    @SerialName("reading") READING("reading"),
    @SerialName("completed") COMPLETED("completed"),
    @SerialName("archived") ARCHIVED("archived"),
}

/** An article. List and search results leave out [cleanedHtml]; the detail endpoint includes it. */
@Serializable
data class ContentResponse(
    val id: String,
    val contentHash: String,
    val cleanedHtml: String? = null,
    val originalUrl: String,
    val canonicalUrl: String? = null,
    val title: String,
    val author: String? = null,
    val publishedAt: Instant? = null,
    val description: String? = null,
    val imageUrls: List<String>? = null,
    val wordCount: Int? = null,
    val sourceType: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** One item in the user's lists, with the article it points at. */
@Serializable
data class UserContentResponse(
    val id: String,
    val userId: String,
    val contentId: String,
    val status: ContentStatus,
    val list: ContentList,
    /** Fraction of the article scrolled (0–1); omitted when zero. */
    val scrollPosition: Double? = null,
    val isFavorite: Boolean,
    val addedAt: Instant,
    val updatedAt: Instant,
    val content: ContentResponse? = null,
)

@Serializable
enum class URLType {
    @SerialName("feed") FEED,
    @SerialName("page") PAGE,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
data class DetectURLResponse(
    /** The URL that was checked (may differ from the request if redirected). */
    val url: String,
    val type: URLType,
    val title: String? = null,
    /** Set when [url] is a social account's feed (resolved from a handle or profile URL). */
    val social: SocialIdentity? = null,
)

/** The social account (Mastodon/fediverse, Bluesky) that publishes a feed. */
@Serializable
data class SocialIdentity(
    /** The server software's name (e.g. "mastodon"), or "bluesky". */
    val platform: String,
    /** "@user@host", or "@handle" for Bluesky; empty when unknown. */
    val handle: String,
)

@Serializable
data class DiscoveredFeed(
    val url: String,
    /** May be empty. */
    val title: String,
)

@Serializable
data class DiscoverFeedResponse(val feeds: List<DiscoveredFeed>)

@Serializable
data class AddURLRequest(
    val url: String,
    val type: URLType? = null,
    val title: String? = null,
    /** Feeds only: where the feed's new items land (backend default: reads). */
    val list: ContentList? = null,
)

@Serializable
data class FeedSubscription(
    val id: String,
    val userId: String,
    val feedId: String,
    val feedUrl: String,
    val title: String,
    val list: ContentList? = null,
    val subscribedAt: Instant,
)

/** The result of adding a URL: a feed subscription or a saved page, told apart by `type`. */
@Serializable
sealed interface AddURLResponse {
    @Serializable
    @SerialName("feed")
    data class Feed(val feedId: String, val subscription: FeedSubscription) : AddURLResponse

    @Serializable
    @SerialName("page")
    data class Page(val content: UserContentResponse) : AddURLResponse
}

/** Source types that can be routed to a list (the `{type}` in the list endpoint). */
@Serializable
enum class SubscriptionType(val rawValue: String) {
    @SerialName("rss") RSS("rss"),
    @SerialName("email") EMAIL("email"),
}

@Serializable
data class RSSSubscriptionData(
    val feedId: String,
    val feedUrl: String,
    val siteUrl: String? = null,
    val pollingTier: String? = null,
    val lastFetchedAt: String? = null,
    /** Set when the feed is published by a social account; listed under Social, not RSS. */
    val social: SocialIdentity? = null,
)

@Serializable
data class EmailSubscriptionData(val emailAddress: String, val filterRules: String? = null)

@Serializable
data class UnifiedSubscription(
    val id: String,
    val type: SubscriptionType,
    val title: String,
    val description: String? = null,
    /** Passed through from the source service as a string. */
    val subscribedAt: String,
    /** Where this source's new items are delivered. */
    val list: ContentList,
    val rssData: RSSSubscriptionData? = null,
    val emailData: EmailSubscriptionData? = null,
)

@Serializable
data class UnifiedSubscriptionsResponse(
    val subscriptions: List<UnifiedSubscription>,
    val totalCount: Int,
    /** Sources that failed to load; their subscriptions are missing from the list. */
    val failedSources: List<SubscriptionType>,
)

@Serializable
data class SetSourceListResponse(val type: SubscriptionType, val key: String, val list: ContentList)

@Serializable
enum class ExtractionFeedbackCategory {
    @SerialName("body_missing_content") BODY_MISSING_CONTENT,
    @SerialName("body_extra_content") BODY_EXTRA_CONTENT,
    @SerialName("images") IMAGES,
    @SerialName("formatting") FORMATTING,
    @SerialName("links") LINKS,
    @SerialName("title") TITLE,
    @SerialName("author") AUTHOR,
    @SerialName("description") DESCRIPTION,
    @SerialName("lead_image") LEAD_IMAGE,
    @SerialName("other") OTHER,
}

@Serializable
data class ExtractionFeedbackRequest(
    val categories: List<ExtractionFeedbackCategory>,
    val comment: String? = null,
)

@Serializable
data class ExtractionFeedbackResponse(
    val contentId: String,
    val categories: List<ExtractionFeedbackCategory>,
    val comment: String? = null,
    val status: Status,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    @Serializable
    enum class Status {
        @SerialName("open") OPEN,
        @SerialName("resolved") RESOLVED,
    }
}

/** A partial update to an item: fields left null are not sent. */
@Serializable
data class UpdateUserContentRequest(
    val status: ContentStatus? = null,
    /** Fraction of the article scrolled (0–1). */
    val scrollPosition: Double? = null,
    val isFavorite: Boolean? = null,
    /** Moves the item to this list (Save to Reads); the backend re-stamps `addedAt`. */
    val list: ContentList? = null,
)

@Serializable
data class ContentCountResponse(val count: Int)

@Serializable
data class SetSourceListRequest(val list: ContentList)

/** The user's newsletter address (email ingest service). */
@Serializable
data class EmailAddressResponse(val emailAddress: String)
