package com.cairnapp.cairnreader.features.reader

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSerializable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.features.articlelist.ArticleRow
import com.cairnapp.cairnreader.features.articlelist.EmptyState
import com.cairnapp.cairnreader.features.reportissue.ReportIssueSheet
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.services.Connectivity
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The reading screen for `Route.Article`. Next article replaces the article shown here, a new
 * [ReaderModel] for it, instead of pushing another screen.
 *
 * [nextArticle] is the presenting list's row after an id (`article(after)`); null when the presenter
 * has no order to follow (no Next button).
 */
@Composable
fun ReaderScreen(
    article: Article, session: UserSession, connectivity: Connectivity, nextArticle: ((String) -> Article?)?,
    onBack: () -> Unit,
) {
    // Saved with the activity's state, like the route, so without the body.
    var current by rememberSerializable { mutableStateOf(article.copy(content = null)) }
    key(current.id) {
        // Ends the model with its article, not with the screen.
        CompositionLocalProvider(LocalViewModelStoreOwner provides rememberViewModelStoreOwner()) {
            val next = nextArticle?.invoke(current.id)
            ReaderScreen(
                viewModel { ReaderModel(current, session) }, session, connectivity, showsNext = nextArticle != null,
                hasNext = next != null, onNext = { if (next != null) current = next.copy(content = null) }, onBack,
            )
        }
    }
}

/** One article: the app bar, the web view (or its loading and offline states) and the sheets. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderScreen(
    model: ReaderModel, session: UserSession, connectivity: Connectivity, showsNext: Boolean, hasNext: Boolean,
    onNext: () -> Unit, onBack: () -> Unit,
) {
    val isOnline by connectivity.isOnline.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val haptics = LocalHapticFeedback.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val openLink = rememberOpenLink {
        scope.launch { snackbar.showSnackbar(resources.getString(R.string.reader_no_browser)) }
    }
    /** The link whose sheet is showing. */
    var link by rememberSaveable { mutableStateOf<Uri?>(null) }
    var isReporting by rememberSaveable { mutableStateOf(false) }

    // The screen's work is the model's, so that it outlives a rotation.
    fun run(action: suspend ReaderModel.() -> Unit) = model.viewModelScope.launch { model.action() }

    LaunchedEffect(model) { model.follow() }
    LaunchedEffect(model) { model.markReadingIfNeeded() }
    LaunchedEffect(model, isOnline) { model.loadBody(isOnline) }
    // The process can be killed in the background without another word.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { run { leave() } }
    DisposableEffect(model) {
        onDispose { run { leave() } }
    }
    LaunchedEffect(model.isFinished) {
        if (model.isFinished) onBack()
    }
    LaunchedEffect(model.savedLinks) {
        if (model.savedLinks > 0) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
    }
    LaunchedEffect(model.alert) {
        model.alert?.let {
            snackbar.showSnackbar(it)
            model.dismissAlert()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { BarButton(R.string.back, R.drawable.ic_arrow_back, onBack) },
                actions = {
                    if (showsNext) {
                        BarButton(R.string.reader_next, R.drawable.ic_arrow_down, onNext, enabled = hasNext)
                    }
                    if (model.article.isFavorite) {
                        BarButton(R.string.reader_unfavorite, R.drawable.ic_bookmark_fill, { run { toggleFavorite() } })
                    } else {
                        BarButton(R.string.reader_favorite, R.drawable.ic_bookmark, { run { toggleFavorite() } })
                    }
                    if (model.article.list == ContentList.FEED) {
                        BarButton(R.string.save_to_reads, R.drawable.ic_read, { run { saveToReads() } })
                    } else {
                        BarButton(R.string.archive, R.drawable.ic_archive, { run { archive() } })
                    }
                    val url = ReaderTemplate.webURL(model.article.url)
                    if (url != null) {
                        val context = LocalContext.current
                        BarButton(
                            R.string.reader_share, R.drawable.ic_share, { context.share(url, model.article.title) },
                        )
                    }
                    MoreMenu(onOpen = url?.let { { openLink(it) } }, onReport = { isReporting = true })
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        // Not the keyboard's: the report sheet would resize the page under it.
        contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
            when (model.display) {
                ReaderModel.Display.LOADING -> CircularProgressIndicator()
                ReaderModel.Display.UNAVAILABLE_OFFLINE ->
                    EmptyState(stringResource(R.string.reader_unavailable_offline), R.drawable.ic_wifi_off)
                ReaderModel.Display.ARTICLE -> ArticleWebView(
                    articleHTML(model.article),
                    restoreFraction = { model.restoreFraction },
                    onScroll = model::scrolled,
                    // The title opens the article in the browser; any other link asks what to do with it.
                    onLink = {
                        val page = it.toString().toHttpUrlOrNull()
                        if (page != null && page == model.article.url.toHttpUrlOrNull()) {
                            openLink(it)
                        } else {
                            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                            link = it
                        }
                    },
                    Modifier.fillMaxSize(),
                )
            }
        }
    }

    link?.let { url ->
        val clipboard = LocalClipboard.current
        LinkSheet(
            url,
            onSave = { run { saveLink(url.toString()) } },
            onOpen = { openLink(url) },
            onCopy = {
                scope.launch {
                    val text = if (ReaderTemplate.isAddress(url)) url.address else url.toString()
                    clipboard.setClipEntry(ClipData.newPlainText(text, text).toClipEntry())
                    // From Android 13 the system says so itself.
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        snackbar.showSnackbar(resources.getString(R.string.reader_link_copied))
                    }
                }
            },
            onDismiss = { link = null },
        )
    }
    if (isReporting) {
        ReportIssueSheet(
            session.read, model.article.id,
            onSent = { scope.launch { snackbar.showSnackbar(resources.getString(R.string.report_sent)) } },
            onDismiss = { isReporting = false },
        )
    }
}

@Composable
private fun BarButton(
    @StringRes label: Int, @DrawableRes icon: Int, onClick: () -> Unit, enabled: Boolean = true,
) {
    IconButton(onClick, enabled = enabled) { Icon(painterResource(icon), stringResource(label)) }
}

@Composable
private fun MoreMenu(onOpen: (() -> Unit)?, onReport: () -> Unit) {
    var isExpanded by remember { mutableStateOf(false) }
    Box {
        BarButton(R.string.reader_more, R.drawable.ic_more_vert, { isExpanded = true })
        DropdownMenu(isExpanded, onDismissRequest = { isExpanded = false }) {
            if (onOpen != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.reader_open)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_open_in_new), null) },
                    onClick = {
                        isExpanded = false
                        onOpen()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.reader_report)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_bug_report), null) },
                onClick = {
                    isExpanded = false
                    onReport()
                },
            )
        }
    }
}

/** What to do with a link tapped in the article, under the site, mail address or phone number it goes to. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LinkSheet(url: Uri, onSave: () -> Unit, onOpen: () -> Unit, onCopy: () -> Unit, onDismiss: () -> Unit) {
    val state = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    val isAddress = ReaderTemplate.isAddress(url)
    ModalBottomSheet(onDismiss, sheetState = state) {
        Text(
            if (isAddress) url.address else ArticleRow.domain(url.toString()) ?: url.toString(),
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
        )
        val actions = if (isAddress) {
            listOf(R.string.reader_open_address to onOpen, R.string.reader_copy_address to onCopy)
        } else {
            listOf(
                R.string.save_to_reads to onSave,
                R.string.reader_open to onOpen,
                R.string.reader_copy_link to onCopy,
            )
        }
        for ((label, action) in actions) {
            ListItem(
                onClick = {
                    action()
                    scope.launch { state.hide() }.invokeOnCompletion { onDismiss() }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            ) { Text(stringResource(label)) }
        }
    }
}

/** The page for [article], with its body text at the user's font size (16 sp, as `bodyLarge`). */
@Composable
private fun articleHTML(article: Article): String {
    val assets = LocalResources.current.assets
    val baseSize = with(LocalDensity.current) { 16.sp.toDp().value }
    val colors = CairnTheme.colors
    return remember(article, baseSize, colors, assets) { ReaderTemplate.html(assets, article, baseSize, colors) }
}

/** The address of a `mailto:` or `tel:` link, without the subject and the like. */
private val Uri.address: String get() = schemeSpecificPart.substringBefore('?').ifEmpty { toString() }

/**
 * Opens a web link in a Custom Tab, and a mail address or phone number in the app that writes or
 * dials (the user still sends or calls); [onFailure] when the device has none.
 */
@Composable
private fun rememberOpenLink(onFailure: () -> Unit): (Uri) -> Unit {
    val context = LocalContext.current
    return { url ->
        try {
            when (url.scheme) {
                "mailto" -> context.startActivity(Intent(Intent.ACTION_SENDTO, url))
                "tel" -> context.startActivity(Intent(Intent.ACTION_DIAL, url))
                else -> CustomTabsIntent.Builder().build().launchUrl(context, url)
            }
        } catch (_: ActivityNotFoundException) {
            onFailure()
        }
    }
}

private fun Context.share(url: Uri, title: String) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, url.toString())
        .putExtra(Intent.EXTRA_TITLE, title)
    startActivity(Intent.createChooser(send, null))
}
