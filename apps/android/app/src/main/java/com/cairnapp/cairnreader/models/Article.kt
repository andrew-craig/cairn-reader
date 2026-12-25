package com.cairnapp.cairnreader.models

import kotlin.math.ceil
import kotlin.time.Instant
import kotlinx.serialization.Serializable

/** An item in the user's Feed or Reads, as the app shows it. */
@Serializable
data class Article(
    /** The content ID (not the user-content ID). */
    val id: String,
    val url: String,
    val title: String,
    val description: String? = null,
    /** Cleaned HTML body; null until the detail has been fetched. */
    val content: String? = null,
    /** Used to tell whether a cached body is stale. */
    val contentHash: String? = null,
    val imageUrl: String? = null,
    val author: String? = null,
    val publishedDate: Instant? = null,
    /** Minutes, at 200 words per minute. */
    val readingTime: Int? = null,
    val isRead: Boolean,
    val isFavorite: Boolean,
    /** Which list the item lives in; the reader's actions differ for Feed items. */
    val list: ContentList,
    val addedAt: Instant,
    val readAt: Instant? = null,
    /** Fraction of the article scrolled (0–1), null when not started. */
    val scrollPosition: Double? = null,
) {
    /**
     * Started but not finished: some scroll progress is saved and the article is not read. The rule
     * of `isPartiallyRead` in `@cairn/shared`; a value above 1 is a legacy pixel offset, not a
     * fraction, and carries no progress.
     */
    val isPartiallyRead: Boolean
        get() = !isRead && scrollPosition != null && scrollPosition > 0 && scrollPosition <= 1
}

/**
 * Builds the app's article from a list, search or detail response. List and search responses carry
 * no body, so `content` stays null until the detail is fetched.
 */
fun Article(userContent: UserContentResponse): Article {
    val isRead = userContent.status == ContentStatus.COMPLETED
    val scrollPosition = userContent.scrollPosition?.takeIf { it > 0 }

    val content = userContent.content ?: return Article(
        id = userContent.contentId, url = "", title = "Unknown Article", description = "",
        isRead = isRead, isFavorite = userContent.isFavorite, list = userContent.list,
        addedAt = userContent.addedAt, scrollPosition = scrollPosition,
    )

    return Article(
        id = content.id,
        url = content.originalUrl,
        title = content.title,
        description = content.description,
        content = content.cleanedHtml,
        contentHash = content.contentHash,
        imageUrl = content.imageUrls?.firstOrNull(),
        author = content.author,
        publishedDate = content.publishedAt,
        readingTime = content.wordCount?.takeIf { it > 0 }?.let { ceil(it / 200.0).toInt() },
        isRead = isRead,
        isFavorite = userContent.isFavorite,
        list = userContent.list,
        addedAt = userContent.addedAt,
        readAt = if (isRead) userContent.updatedAt else null,
        scrollPosition = scrollPosition,
    )
}
