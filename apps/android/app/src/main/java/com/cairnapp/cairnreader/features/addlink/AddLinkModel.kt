package com.cairnapp.cairnreader.features.addlink

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cairnapp.cairnreader.models.AddURLRequest
import com.cairnapp.cairnreader.models.AddURLResponse
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.DetectURLResponse
import com.cairnapp.cairnreader.models.DiscoveredFeed
import com.cairnapp.cairnreader.models.URLType
import com.cairnapp.cairnreader.services.ReadService
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Saves a link to Reads or subscribes to a feed.
 *
 * Each URL change detects (debounced) whether the URL is a feed or a page, superseding any detection
 * still running; until the current URL is detected, Add is ignored, so a stale result never sends the
 * wrong type or list. A detected feed offers where its new items go (default Reads, Feed for a social
 * account); a page always lands in Reads. In [Mode.FEED] a page can only go through Find feed. A social
 * handle (`@user@host`, `@name.bsky.social`) is detected as typed; the feed it resolves to is what gets
 * added, and a handle that resolves to nothing is refused.
 */
class AddLinkModel(
    val mode: Mode,
    private val detect: suspend (url: String) -> DetectURLResponse,
    private val discover: suspend (url: String) -> List<DiscoveredFeed>,
    private val add: suspend (AddURLRequest) -> AddURLResponse,
    private val debounce: Duration = DETECT_DEBOUNCE,
) : ViewModel() {
    /** [LINK] saves a page or subscribes to a feed (Reads); [FEED] subscribes only (RSS). */
    enum class Mode { LINK, FEED }

    constructor(read: ReadService, mode: Mode) : this(mode, read::detectURL, read::discoverFeed, read::addURL)

    private var urlText by mutableStateOf("")

    /** The URL field's text. */
    var url: String
        get() = urlText
        set(value) {
            if (value == urlText) return
            urlText = value
            urlChanged()
        }

    /**
     * Where a subscribed feed's new items land. Reads is the backend default; a social account defaults
     * to Feed (short posts to skim).
     */
    var list by mutableStateOf(ContentList.READS)

    /** The current URL's detection; null until it is detected. */
    var detection by mutableStateOf<DetectURLResponse?>(null)
        private set

    /** The current URL is waiting for, or in, detection. */
    var isDetecting by mutableStateOf(false)
        private set
    var isDiscovering by mutableStateOf(false)
        private set
    var isAdding by mutableStateOf(false)
        private set

    /** Shown under the URL field; cleared by editing it. */
    var error by mutableStateOf<String?>(null)
        private set

    /** Find feed found more than one; the user picks one. Set to null to dismiss. */
    var feedChoices by mutableStateOf<List<DiscoveredFeed>?>(null)

    /** What was added; set once, when the add succeeds. */
    var successMessage by mutableStateOf<String?>(null)
        private set

    private var detectTask: Job? = null

    /** The sheet has gone: a late discovery is not applied. */
    private var isClosed = false

    // region State

    val isFeed: Boolean get() = detection?.type == URLType.FEED

    /** Whether the URL field holds a social handle rather than a URL. */
    val isHandle: Boolean get() = isSocialHandle(url)

    /** Whether Add is offered: in [Mode.FEED] only once a feed is detected, or for a handle. */
    val showsAdd: Boolean get() = mode == Mode.LINK || isFeed || isHandle

    /**
     * Whether Find feed is offered: for anything not detected as a feed. A handle has no site to
     * search.
     */
    val showsFindFeed: Boolean get() = !isFeed && !isHandle

    val canAdd: Boolean get() = !isAdding && !isDetecting && url.isNotBlank()
    val canFindFeed: Boolean get() = !isAdding && !isDiscovering && url.isNotBlank()

    /** Only a submit in flight blocks closing; detection and discovery are background work. */
    val canDismiss: Boolean get() = !isAdding

    val addTitle: String
        get() = when {
            isAdding -> "Adding…"
            isDetecting -> "Detecting…"
            isFeed -> "Add Feed"
            else -> "Add"
        }

    /** What the URL was detected as, when known. */
    val summary: String?
        get() = when (detection?.type) {
            URLType.FEED -> detection?.title?.let { "RSS feed: $it" } ?: "RSS feed"
            URLType.PAGE -> detection?.title?.let { "Article: $it" } ?: "Article"
            URLType.UNKNOWN, null -> null
        }

    // endregion
    // region Actions

    /** The keyboard's Done: Add where it is offered, else Find feed. */
    suspend fun submit() = if (showsAdd) addURL() else findFeed()

    /** Saves the page or subscribes to the feed. Ignored while the URL is being detected. */
    suspend fun addURL() {
        if (!showsAdd || isDetecting || isAdding) return
        val detection = detection
        val submitURL = when {
            // A social account (handle or profile URL) is added by its resolved feed URL.
            detection?.social != null -> detection.url
            isHandle -> {
                error = "Couldn't find that account"
                return
            }
            else -> normalized(url)
        }
        if (submitURL == null) {
            error = "Please enter a valid URL"
            return
        }
        error = null
        isAdding = true
        try {
            val request = AddURLRequest(
                submitURL, detection?.type, detection?.title,
                // Only feeds have a destination to choose; pages always land in Reads.
                list = if (isFeed) list else null,
            )
            successMessage = successMessage(add(request))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = message(e)
        } finally {
            isAdding = false
        }
    }

    /**
     * Looks for feeds advertised by the page: one replaces the URL (which is then detected as a feed),
     * several are offered in [feedChoices].
     */
    suspend fun findFeed() {
        if (isDiscovering || isAdding || isHandle) return
        val normalized = normalized(url)
        if (normalized == null) {
            error = "Please enter a valid URL"
            return
        }
        error = null
        isDiscovering = true
        // A failure answers no feeds (`ReadService.discoverFeed`).
        val feeds = discover(normalized)
        if (isClosed) return
        isDiscovering = false
        // An edit during the discovery makes its result stale.
        if (normalized(url) != normalized) return
        when (feeds.size) {
            0 -> error = "No RSS feed found for this site"
            1 -> url = feeds[0].url
            else -> feedChoices = feeds
        }
    }

    /** The sheet has gone: abandons detection and any discovery still running. */
    fun close() {
        isClosed = true
        detectTask?.cancel()
        isDetecting = false
        isDiscovering = false
    }

    override fun onCleared() = close()

    // endregion

    private fun urlChanged() {
        error = null
        detectTask?.cancel()
        // The previous URL's result (and its list default) must not describe this one.
        detection = null
        list = ContentList.READS
        // A handle goes to detection as typed; detection resolves it to a feed.
        val target = if (isHandle) url.trim() else normalized(url)
        if (target == null) {
            isDetecting = false
            return
        }
        isDetecting = true
        detectTask = viewModelScope.launch {
            delay(debounce)
            val result = try {
                detect(target)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The user can still add.
                DetectURLResponse(target, URLType.UNKNOWN)
            }
            detection = result
            if (result.social != null) list = ContentList.FEED
            isDetecting = false
        }
    }

    companion object {
        /** Detection starts this long after the last edit of the URL. */
        val DETECT_DEBOUNCE = 300.milliseconds

        private val ACTIVITY_PUB_HANDLE = Regex("""@?[A-Za-z0-9_.\-]+@[A-Za-z0-9\-]+(\.[A-Za-z0-9\-]+)+""")
        private val BLUESKY_HANDLE = Regex("""@[A-Za-z0-9\-]+(\.[A-Za-z0-9\-]+)+""")

        /**
         * Whether the text is a social handle: `@user@host` (or `user@host`) for ActivityPub servers,
         * `@name.bsky.social` (a single `@` and a domain) for Bluesky. Mirrors `pkg/rss/social`.
         */
        fun isSocialHandle(text: String): Boolean {
            val trimmed = text.trim()
            return ACTIVITY_PUB_HANDLE.matches(trimmed) || BLUESKY_HANDLE.matches(trimmed)
        }

        /** The trimmed URL with `https://` added when it has no scheme; null when it is not a URL. */
        fun normalized(text: String): String? {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return null
            val hasScheme = trimmed.startsWith("http://") || trimmed.startsWith("https://")
            return (if (hasScheme) trimmed else "https://$trimmed").takeIf { it.toHttpUrlOrNull() != null }
        }

        private fun successMessage(response: AddURLResponse): String = when (response) {
            is AddURLResponse.Feed -> {
                val list = if (response.subscription.list == ContentList.FEED) "Feed" else "Reads"
                "Subscribed to ${response.subscription.title}. New items will appear in $list."
            }
            is AddURLResponse.Page -> "Article added to reading list"
        }

        /** The user's wording for a failed add. */
        private fun message(error: Exception): String {
            val message = error.message ?: error.toString()
            return when {
                "already subscribed" in message -> "Already subscribed to this feed"
                "Failed to subscribe" in message -> "Failed to subscribe to feed"
                "Failed to add" in message -> "Failed to add article"
                else -> message
            }
        }
    }
}
