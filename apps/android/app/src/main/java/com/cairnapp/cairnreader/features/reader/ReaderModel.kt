package com.cairnapp.cairnreader.features.reader

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.models.AddURLRequest
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.store.ArticleMutations
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The reader of one article. It starts from the route's [Article]; while the store has a row for the
 * id (every Reads item) it shows that row, followed through `observeArticle`, so favourite, read
 * state and a value re-synced after a rejection are never held twice. An article the store does not
 * hold (Feed, and Bookmarks or search results outside the store) keeps the route's value with the
 * reader's own edits applied. Every edit goes through [ArticleMutations] without waiting for the
 * backend.
 *
 * Main thread only. An edit runs to its end once started: the screen that made it may be gone, and
 * its `viewModelScope` with it, before the database has answered.
 */
class ReaderModel(
    article: Article, private val session: UserSession, private val saveInterval: Duration = SAVE_INTERVAL,
) : ViewModel() {
    /** What the reader shows. */
    enum class Display {
        LOADING,
        ARTICLE,

        /** Offline with no body stored. */
        UNAVAILABLE_OFFLINE,
    }

    /** One reading of the web view's scroll geometry, in pixels from the top of the content. */
    data class Scroll(
        val offset: Double,
        val viewport: Double,
        val contentHeight: Double,
        /** The page and its images have loaded; before that the content still grows. */
        val hasLoaded: Boolean,
        /**
         * The user is scrolling the page (dragging or flinging it, or with a wheel or keys). Every
         * other reading is the web view's own, not where the reader went: the layout at load, the
         * restore, or a reset when its renderer dies. One taken before the page has its layout has a
         * content height of about the viewport, which reads as the end of the article.
         */
        val isUserScrolling: Boolean,
    )

    private data class Body(val content: String, val contentHash: String?)

    /** The route's value with the reader's own edits, for an article the store does not hold. */
    private var route by mutableStateOf(article)

    /** The store's row, once one was found. */
    private var stored by mutableStateOf<Article?>(null)

    /** A body fetched by this reader. */
    private var fetched by mutableStateOf<Body?>(null)
    private var isLoadingBody by mutableStateOf(article.content == null)
    private var isOnline by mutableStateOf(true)

    /** Archived or saved to Reads: the screen pops. */
    var isFinished by mutableStateOf(false)
        private set
    private var isSavingToReads = false

    /** What to tell the user (a link save's outcome or a store failure); [dismissAlert] clears it. */
    var alert by mutableStateOf<String?>(null)
        private set

    /** Bumped by each saved link, for the success haptic. */
    var savedLinks by mutableIntStateOf(0)
        private set

    /**
     * Progress is a Reads concern: Feed items are skimmed and triaged by Save to Reads, and writing
     * progress for them would also queue outbox rows.
     */
    val tracksProgress = article.list == ContentList.READS

    /** The fraction to restore: the saved one, then the last one confirmed while reading. */
    var restoreFraction = article.savedFraction
        private set
    private var hasScrolled = false
    private var hasMarkedCompleted = article.isRead
    private var hasMarkedReading = false

    /** The last fraction saved (at first the article's own): an unchanged one is not saved again. */
    private var savedFraction = restoreFraction

    // A route value with a body comes from the store, which drops a body whose hash changed.
    private var bodyIsCurrent = article.content != null
    private var loadGeneration = 0
    private var lastSave: TimeMark? = null
    private var trailingSave: Job? = null

    /** One save at a time, in the order they were made, so the last one made is the last write. */
    private val saving = Mutex()

    // region State

    /**
     * The article as shown: the stored row if there is one, else the route's value; the body this
     * reader fetched wins over both.
     */
    val article: Article
        get() {
            val article = stored ?: route
            return fetched?.let { article.copy(content = it.content, contentHash = it.contentHash) } ?: article
        }

    val display: Display
        get() = when {
            article.content != null -> Display.ARTICLE
            isLoadingBody -> Display.LOADING
            // Online with a failed fetch: the template shows the description.
            isOnline -> Display.ARTICLE
            else -> Display.UNAVAILABLE_OFFLINE
        }

    // endregion
    // region Lifecycle

    /**
     * Follows the store's row until cancelled; the screen runs it while it is shown. A row that goes
     * away (archived) leaves the last value shown.
     */
    suspend fun follow() {
        try {
            session.articles.observeArticle(route.id).collect {
                if (it != null) {
                    adopt(it)
                    stored = it
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Observing the article failed", e)
        }
    }

    /**
     * Loads the body unless the one shown is current: a stored body whose hash matches the route's
     * is, otherwise it is fetched (never offline) and saved to the store. The screen runs it again
     * on every change of [isOnline], so it retries when connectivity returns.
     */
    suspend fun loadBody(isOnline: Boolean) {
        this.isOnline = isOnline
        if (bodyIsCurrent) return
        loadGeneration += 1
        val generation = loadGeneration
        isLoadingBody = true
        fetchBody(isOnline)
        // Not when cancelled: the next load, after a rotation say, carries on with the spinner.
        if (generation == loadGeneration) isLoadingBody = false
    }

    private suspend fun fetchBody(isOnline: Boolean) {
        val id = route.id
        try {
            val snapshot = session.articles.getById(id)
            // `follow` may not have delivered it yet, and the page would show without its body.
            if (snapshot != null) adopt(snapshot)
            val hash = snapshot?.contentHash
            if (snapshot?.content != null && hash != null && hash == route.contentHash) {
                bodyIsCurrent = true
                return
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Reading the stored article failed", e)
        }
        if (!isOnline) return
        try {
            val detail = Article(session.read.getContentById(id))
            val content = detail.content ?: return
            fetched = Body(content, detail.contentHash)
            bodyIsCurrent = true
            session.articles.saveBody(id, content, detail.contentHash)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Loading the article body failed", e)
        }
    }

    /**
     * Marks a Reads article that is not read as being read, once; what opening the reader does. The
     * store is asked first, as a route restored after process death has the state it was opened with.
     */
    suspend fun markReadingIfNeeded() {
        if (!tracksProgress || hasMarkedCompleted || hasMarkedReading) return
        hasMarkedReading = true
        mutate("Marking the article reading") {
            session.articles.getById(route.id)?.let(::adopt)
            if (!hasMarkedCompleted) markReading(route.id)
        }
    }

    /**
     * Takes the store's row, and its progress: a route restored after process death has the progress
     * it was opened with, not what was read since. Until the first scroll only; from there the reader
     * knows better.
     */
    private fun adopt(snapshot: Article) {
        if (stored == null) stored = snapshot
        if (!tracksProgress || hasScrolled) return
        restoreFraction = snapshot.savedFraction
        savedFraction = restoreFraction
        hasMarkedCompleted = hasMarkedCompleted || snapshot.isRead
    }

    /**
     * Takes a reading of the scroll geometry. Only a reading taken once the page has loaded and while
     * the user is scrolling counts. For any article it is where the page is restored when it loads
     * again, after a rotation say; for a Reads article it is also saved, at most once per
     * [saveInterval], and marks the article completed once [COMPLETED_THRESHOLD] of it has been read.
     */
    fun scrolled(scroll: Scroll) {
        if (!scroll.hasLoaded || !scroll.isUserScrolling || scroll.contentHeight <= 0) return
        restoreFraction = (scroll.offset / scroll.contentHeight).coerceIn(0.0, 1.0)
        hasScrolled = true
        if (!tracksProgress) return
        if (!hasMarkedCompleted &&
            (scroll.offset + scroll.viewport) / scroll.contentHeight >= COMPLETED_THRESHOLD
        ) {
            hasMarkedCompleted = true
            viewModelScope.launch {
                mutate("Marking the article completed") { markCompleted(route.id, readAt = Clock.System.now()) }
            }
        }
        throttledSave()
    }

    /**
     * Saves the last confirmed position once more, on the way out and when the app goes to the
     * background, unless the article left Reads from here; nothing if it was never scrolled, so the
     * pre-restore offset is never saved. (Every save is skipped when the fraction is the one last
     * saved.)
     */
    suspend fun leave() {
        trailingSave?.cancel()
        trailingSave = null
        if (tracksProgress && hasScrolled && !isFinished) saveScrollPosition(restoreFraction)
    }

    // endregion
    // region Actions

    /** Toggles the favourite. A stored article shows the store's value; any other keeps the edit. */
    suspend fun toggleFavorite() {
        val isFavorite = !article.isFavorite
        if (stored == null) route = route.copy(isFavorite = isFavorite)
        mutate("Setting the favourite") { setFavorite(route.id, isFavorite) }
    }

    /** Archives a Reads item and pops at once; the lists follow the store. */
    suspend fun archive() {
        isFinished = true
        mutate("Archiving") { archive(route.id) }
    }

    /**
     * Saves a Feed item to Reads, then pops. A store failure keeps the reader open; a second tap
     * while the write runs is ignored.
     */
    suspend fun saveToReads() {
        if (isFinished || isSavingToReads) return
        isSavingToReads = true
        if (mutate("Saving to Reads") { saveToReads(article) }) {
            isFinished = true
        } else {
            alert = "Failed to save to Reads"
        }
        isSavingToReads = false
    }

    /** Saves a link tapped in the article to Reads, also when the reader is left meanwhile. */
    suspend fun saveLink(url: String) = withContext(NonCancellable) {
        try {
            session.read.addURL(AddURLRequest(url))
            savedLinks += 1
            alert = "Link saved to your reading list."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Saving a link failed", e)
            alert = "Failed to save link. Please try again."
        }
    }

    fun dismissAlert() {
        alert = null
    }

    // endregion

    /**
     * Leading and trailing: saves at once when idle, else once at the end of the interval with the
     * latest position.
     */
    private fun throttledSave() {
        val elapsed = lastSave?.elapsedNow()
        if (elapsed != null && elapsed < saveInterval) {
            if (trailingSave != null) return
            trailingSave = viewModelScope.launch {
                delay(saveInterval - elapsed)
                trailingSave = null
                lastSave = TimeSource.Monotonic.markNow()
                saveScrollPosition(restoreFraction)
            }
            return
        }
        lastSave = TimeSource.Monotonic.markNow()
        val fraction = restoreFraction
        viewModelScope.launch { saveScrollPosition(fraction) }
    }

    private suspend fun saveScrollPosition(fraction: Double) {
        withContext(NonCancellable) {
            saving.withLock {
                if (fraction == savedFraction) return@withLock
                savedFraction = fraction
                mutate("Saving the scroll position") { saveScrollPosition(route.id, fraction) }
            }
        }
    }

    /** Whether [mutation] was made; a failure is the database's, and logged. */
    private suspend fun mutate(what: String, mutation: suspend ArticleMutations.() -> Unit): Boolean =
        withContext(NonCancellable) {
            try {
                session.mutations.mutation()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "$what failed", e)
                false
            }
        }

    companion object {
        /** Fraction of the article read, `(offset + viewport) / contentHeight`, at which it is completed. */
        const val COMPLETED_THRESHOLD = 0.95

        /** Minimum time between scroll position saves while scrolling. */
        val SAVE_INTERVAL = 1.seconds
        private const val TAG = "reader"

        /** The saved position; a value above 1 is a legacy pixel offset, not a fraction. */
        private val Article.savedFraction: Double get() = scrollPosition?.takeIf { it <= 1 } ?: 0.0
    }
}
