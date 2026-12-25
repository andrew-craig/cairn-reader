package com.cairnapp.cairnreader.features.subscriptions

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.SubscriptionType
import com.cairnapp.cairnreader.models.UnifiedSubscription
import com.cairnapp.cairnreader.services.ReadService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * One kind of source (RSS feeds, social accounts or newsletter senders) with the list each delivers to.
 * Routing changes and unsubscribes are optimistic: the row changes at once and is put back, with an
 * error, if the server refuses. Once started they are sent even if the user leaves the screen.
 */
class SubscriptionListModel(private val read: ReadService, val kind: Kind) : ViewModel() {
    enum class Kind {
        /** Ordinary RSS/Atom feeds. */
        RSS,

        /** Feeds of social accounts (RSS subscriptions tagged with the account). */
        SOCIAL,
        NEWSLETTERS,
        ;

        fun includes(subscription: UnifiedSubscription): Boolean = when (this) {
            RSS -> subscription.type == SubscriptionType.RSS && subscription.rssData?.social == null
            SOCIAL -> subscription.type == SubscriptionType.RSS && subscription.rssData?.social != null
            NEWSLETTERS -> subscription.type == SubscriptionType.EMAIL
        }
    }

    /** The `{type}`/`{key}` the list endpoint routes by. */
    data class SourceRoute(val type: SubscriptionType, val key: String)

    var subscriptions by mutableStateOf(emptyList<UnifiedSubscription>())
        private set

    /** True until the first load finishes. */
    var isLoading by mutableStateOf(true)
        private set

    /** Shown in a snackbar; the screen clears it. */
    var errorMessage by mutableStateOf<String?>(null)

    /** The newsletter ingest address (newsletters only), or why it could not be loaded. */
    var emailAddress by mutableStateOf<String?>(null)
        private set
    var emailAddressError by mutableStateOf<String?>(null)
        private set

    /** Whether any row offers the Feed/Reads choice (the note about new items goes with it). */
    val isRoutable: Boolean get() = subscriptions.any { route(it) != null }

    fun subtitle(subscription: UnifiedSubscription): String? = when (kind) {
        Kind.RSS -> subscription.rssData?.feedUrl ?: subscription.description
        Kind.SOCIAL ->
            subscription.rssData?.social?.handle?.takeIf { it.isNotEmpty() } ?: subscription.rssData?.feedUrl
        Kind.NEWSLETTERS -> subscription.emailData?.emailAddress ?: subscription.description
    }

    suspend fun load() {
        try {
            subscriptions = read.listAllSubscriptions().subscriptions.filter(kind::includes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Loading subscriptions failed", e)
            errorMessage = "Failed to load subscriptions. Please try again."
        } finally {
            isLoading = false
        }
    }

    /** Routes the source's new items to [list]; picking the current list does nothing. */
    suspend fun setList(list: ContentList, subscription: UnifiedSubscription) {
        val route = route(subscription) ?: return
        val previous = subscriptions.find { it.id == subscription.id }?.list ?: return
        if (previous == list) return
        update(subscription.id, list)
        withContext(NonCancellable) {
            try {
                read.setSourceList(route.type, route.key, list)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Updating the source list failed", e)
                update(subscription.id, previous)
                errorMessage = "Failed to update. Please try again."
            }
        }
    }

    /** Removes the feed at once and puts it back where it was if the server refuses. */
    suspend fun unsubscribe(subscription: UnifiedSubscription) {
        val feedID = subscription.rssData?.feedId ?: return
        val index = subscriptions.indexOfFirst { it.id == subscription.id }
        if (!canUnsubscribe(subscription) || index < 0) return
        subscriptions = subscriptions.filterNot { it.id == subscription.id }
        withContext(NonCancellable) {
            try {
                read.unsubscribeFromRSSFeed(feedID)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Unsubscribing failed", e)
                // A reload during the request may already have brought it back.
                val others = subscriptions.filterNot { it.id == subscription.id }
                val at = minOf(index, others.size)
                subscriptions = others.take(at) + subscription + others.drop(at)
                errorMessage = "Failed to unsubscribe. Please try again."
            }
        }
    }

    /** Fetches the newsletter address once; a failure stays until the screen is shown again. */
    suspend fun loadEmailAddress() {
        if (emailAddress != null) return
        try {
            emailAddress = read.getOrCreateEmailAddress()
            emailAddressError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Loading the newsletter address failed", e)
            emailAddressError = "Unable to load address"
        }
    }

    private fun update(id: String, list: ContentList) {
        subscriptions = subscriptions.map { if (it.id == id) it.copy(list = list) else it }
    }

    companion object {
        private const val TAG = "subscriptions"

        /** How the list endpoint addresses [subscription], or null when it cannot be routed. */
        fun route(subscription: UnifiedSubscription): SourceRoute? = when (subscription.type) {
            SubscriptionType.RSS -> subscription.rssData?.let { SourceRoute(SubscriptionType.RSS, it.feedId) }
            SubscriptionType.EMAIL -> SourceRoute(SubscriptionType.EMAIL, subscription.id)
        }

        /** Only RSS feeds can be unsubscribed from. */
        fun canUnsubscribe(subscription: UnifiedSubscription): Boolean =
            subscription.type == SubscriptionType.RSS && subscription.rssData != null
    }
}
