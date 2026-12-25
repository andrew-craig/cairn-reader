package com.cairnapp.cairnreader.features.you

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.cairnapp.cairnreader.features.subscriptions.SubscriptionListModel
import com.cairnapp.cairnreader.models.SubscriptionType
import com.cairnapp.cairnreader.services.ReadService
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.supervisorScope

/**
 * The counts on the You tab. Subscriptions and bookmarks are fetched concurrently and fail
 * independently, so a broken endpoint does not hide the other counts. The bookmarks count is the
 * server's, so a favourite edit makes it stale only once the outbox has sent it.
 */
class YouModel(private val read: ReadService, private val now: () -> Instant = Clock.System::now) : ViewModel() {
    /** Null until first loaded; a failed fetch keeps the last value. */
    var rssCount by mutableStateOf<Int?>(null)
        private set
    var socialCount by mutableStateOf<Int?>(null)
        private set
    var newslettersCount by mutableStateOf<Int?>(null)
        private set
    var bookmarksCount by mutableStateOf<Int?>(null)
        private set

    /** The first failure of the last fetch (subscriptions before bookmarks). */
    var errorMessage by mutableStateOf<String?>(null)
        private set

    /** Whether the tab is on screen, set by `YouScreen`: a favourite change then refetches at once. */
    var isVisible = false

    private var lastFetchedAt: Instant? = null
    private var isLoading = false

    /** Favourite changes seen, so a fetch that overlaps one does not start the clock. */
    private var favoriteChanges = 0

    /**
     * Makes the counts stale on each favourite edit the server accepted (`Outbox.favoriteChanges`),
     * fetching at once while the tab is visible. `MainTabsModel` runs it for the whole session, so a
     * change made while You is hidden is not missed.
     */
    suspend fun followFavoriteChanges(changes: Flow<Unit>) = changes.collect {
        favoriteChanges += 1
        lastFetchedAt = null
        if (isVisible) refreshIfStale()
    }

    /**
     * Fetches the counts unless the last fully successful fetch is under [REFETCH_INTERVAL] old and no
     * favourite change has been sent since.
     */
    suspend fun refreshIfStale() {
        if (isLoading) return
        lastFetchedAt?.let { if (now() - it <= REFETCH_INTERVAL) return }
        isLoading = true
        val changesAtStart = favoriteChanges
        try {
            val failure = fetch()
            errorMessage = failure
            // Only a fully successful fetch starts the clock, so a failure is retried on next appear;
            // so does a favourite change sent during the fetch, which the count may not include.
            if (failure == null && favoriteChanges == changesAtStart) lastFetchedAt = now()
        } finally {
            isLoading = false
        }
    }

    /** Fetches both and returns the first failure's message. */
    private suspend fun fetch(): String? = supervisorScope {
        val subscriptions = async { read.listAllSubscriptions() }
        val bookmarks = async { read.countUserContents(isFavorite = true) }
        var failure: String? = null
        try {
            val all = subscriptions.await().subscriptions
            rssCount = all.count(SubscriptionListModel.Kind.RSS::includes)
            socialCount = all.count(SubscriptionListModel.Kind.SOCIAL::includes)
            newslettersCount = all.count { it.type == SubscriptionType.EMAIL }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Fetching subscriptions failed", e)
            failure = "Failed to load subscription data"
        }
        try {
            bookmarksCount = bookmarks.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Fetching bookmarks failed", e)
            failure = failure ?: "Failed to load bookmark data"
        }
        failure
    }

    companion object {
        /** Minimum time between fetches triggered by the tab appearing. */
        val REFETCH_INTERVAL = 30.seconds
        private const val TAG = "you"
    }
}
