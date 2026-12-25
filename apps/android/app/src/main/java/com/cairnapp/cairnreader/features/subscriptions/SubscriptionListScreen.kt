package com.cairnapp.cairnreader.features.subscriptions

import android.content.ClipData
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.features.addlink.AddLinkModel
import com.cairnapp.cairnreader.features.addlink.AddLinkSheet
import com.cairnapp.cairnreader.features.articlelist.EmptyState
import com.cairnapp.cairnreader.features.subscriptions.SubscriptionListModel.Kind
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.UnifiedSubscription
import com.cairnapp.cairnreader.services.Connectivity
import kotlinx.coroutines.launch

/**
 * RSS, Social or Newsletters, pushed from You: each source with a Feed/Reads menu for where its new items
 * go. RSS feeds and social accounts can be unsubscribed (swipe or menu, then confirm) and added through the
 * add-link sheet in feed mode; Newsletters shows the ingest address from its add button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionListScreen(session: UserSession, connectivity: Connectivity, kind: Kind, onBack: () -> Unit) {
    val model = viewModel { SubscriptionListModel(session.read, kind) }
    val snackbar = remember { SnackbarHostState() }
    var isAdding by rememberSaveable { mutableStateOf(false) }
    var isRefreshing by remember { mutableStateOf(false) }
    var unsubscribingID by rememberSaveable { mutableStateOf<String?>(null) }

    // Each time the screen is shown. The work is the model's, so leaving does not cancel it halfway.
    LaunchedEffect(model) {
        model.viewModelScope.launch { model.load() }
        if (kind == Kind.NEWSLETTERS) model.viewModelScope.launch { model.loadEmailAddress() }
    }
    val error = model.errorMessage
    LaunchedEffect(error) {
        if (error != null) {
            snackbar.showSnackbar(error)
            model.errorMessage = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(kind.title)) },
                navigationIcon = {
                    IconButton(onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                    }
                },
                actions = {
                    IconButton(onClick = { isAdding = true }) {
                        Icon(painterResource(R.drawable.ic_add), stringResource(kind.addTitle))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing,
            onRefresh = {
                isRefreshing = true
                model.viewModelScope.launch { model.load() }.invokeOnCompletion { isRefreshing = false }
            },
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
        ) {
            LazyColumn(Modifier.fillMaxSize()) {
                items(model.subscriptions, key = { it.id }) { subscription ->
                    SubscriptionRow(
                        subscription, model.subtitle(subscription),
                        onListChange = { model.viewModelScope.launch { model.setList(it, subscription) } },
                        onUnsubscribe = { unsubscribingID = subscription.id },
                        Modifier.animateItem(),
                    )
                }
                if (model.isRoutable) {
                    item {
                        Text(
                            stringResource(R.string.routing_note),
                            Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (model.subscriptions.isEmpty()) {
                    // In the list, so that it can be pulled to refresh.
                    item {
                        if (model.isLoading) {
                            Box(Modifier.fillParentMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                        } else {
                            EmptyState(stringResource(kind.emptyTitle), kind.icon, Modifier.fillParentMaxSize())
                        }
                    }
                }
            }
        }
    }

    if (isAdding) {
        if (kind == Kind.NEWSLETTERS) {
            NewsletterAddressDialog(model, snackbar, onDismiss = { isAdding = false })
        } else {
            AddLinkSheet(
                session.read, AddLinkModel.Mode.FEED, connectivity,
                onAdded = { model.viewModelScope.launch { model.load() } },
                onDismiss = { isAdding = false },
            )
        }
    }
    model.subscriptions.find { it.id == unsubscribingID }?.let { subscription ->
        AlertDialog(
            onDismissRequest = { unsubscribingID = null },
            confirmButton = {
                TextButton(
                    onClick = {
                        unsubscribingID = null
                        model.viewModelScope.launch { model.unsubscribe(subscription) }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.unsubscribe)) }
            },
            dismissButton = {
                TextButton(onClick = { unsubscribingID = null }) { Text(stringResource(R.string.cancel)) }
            },
            title = { Text(stringResource(R.string.unsubscribe)) },
            text = { Text(stringResource(R.string.unsubscribe_message, subscription.title)) },
        )
    }
}

@Composable
private fun SubscriptionRow(
    subscription: UnifiedSubscription, subtitle: String?, onListChange: (ContentList) -> Unit,
    onUnsubscribe: () -> Unit, modifier: Modifier,
) {
    if (!SubscriptionListModel.canUnsubscribe(subscription)) {
        SubscriptionItem(subscription, subtitle, onListChange, onUnsubscribe = null, modifier)
        return
    }
    val state = rememberSwipeToDismissBoxState()
    val scope = rememberCoroutineScope()
    SwipeToDismissBox(
        state,
        backgroundContent = {
            // The row's rounded corners would show it at rest.
            if (state.dismissDirection == SwipeToDismissBoxValue.Settled) return@SwipeToDismissBox
            Row(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.error).padding(horizontal = 24.dp),
                Arrangement.spacedBy(8.dp, Alignment.End),
                Alignment.CenterVertically,
            ) {
                val color = MaterialTheme.colorScheme.onError
                Icon(painterResource(R.drawable.ic_delete), contentDescription = null, tint = color)
                Text(stringResource(R.string.unsubscribe), color = color, style = MaterialTheme.typography.labelLarge)
            }
        },
        modifier,
        enableDismissFromStartToEnd = false,
        onDismiss = {
            // Nothing is removed until the user confirms.
            onUnsubscribe()
            scope.launch { state.reset() }
        },
    ) { SubscriptionItem(subscription, subtitle, onListChange, onUnsubscribe) }
}

@Composable
private fun SubscriptionItem(
    subscription: UnifiedSubscription, subtitle: String?, onListChange: (ContentList) -> Unit,
    onUnsubscribe: (() -> Unit)?, modifier: Modifier = Modifier,
) {
    val unsubscribe = stringResource(R.string.unsubscribe)
    ListItem(
        modifier.semantics(mergeDescendants = true) {
            if (onUnsubscribe != null) {
                customActions = listOf(
                    CustomAccessibilityAction(unsubscribe) {
                        onUnsubscribe()
                        true
                    },
                )
            }
        },
        trailingContent = if (SubscriptionListModel.route(subscription) == null) {
            null
        } else {
            { ListMenu(subscription, onListChange, onUnsubscribe) }
        },
        supportingContent = subtitle?.let {
            { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
    ) {
        Text(
            subscription.title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

/** Where the source's new items go, and Unsubscribe for those who do not swipe. */
@Composable
private fun ListMenu(
    subscription: UnifiedSubscription, onListChange: (ContentList) -> Unit, onUnsubscribe: (() -> Unit)?,
) {
    var isExpanded by remember { mutableStateOf(false) }
    Box {
        val list = stringResource(subscription.list.title)
        val description = stringResource(R.string.routing_description, subscription.title, list)
        TextButton(
            onClick = { isExpanded = true },
            Modifier.semantics { contentDescription = description },
            contentPadding = ButtonDefaults.TextButtonContentPadding,
        ) {
            Text(list)
            Icon(
                painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                Modifier.padding(start = 4.dp).size(16.dp).rotate(90f),
            )
        }
        DropdownMenu(isExpanded, onDismissRequest = { isExpanded = false }) {
            for (choice in ContentList.entries) {
                DropdownMenuItem(
                    text = { Text(stringResource(choice.title)) },
                    onClick = {
                        isExpanded = false
                        onListChange(choice)
                    },
                    Modifier.semantics { selected = choice == subscription.list },
                    trailingIcon = if (choice == subscription.list) {
                        { Icon(painterResource(R.drawable.ic_check), contentDescription = null) }
                    } else {
                        null
                    },
                )
            }
            if (onUnsubscribe != null) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.unsubscribe)) },
                    onClick = {
                        isExpanded = false
                        onUnsubscribe()
                    },
                    colors = MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error),
                )
            }
        }
    }
}

/** The newsletter ingest address with a copy button, shown from the Newsletters add button. */
@Composable
private fun NewsletterAddressDialog(model: SubscriptionListModel, snackbar: SnackbarHostState, onDismiss: () -> Unit) {
    val clipboard = LocalClipboard.current
    val copied = stringResource(R.string.copied)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            val address = model.emailAddress
            TextButton(
                onClick = {
                    onDismiss()
                    model.viewModelScope.launch {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, address)))
                        // From Android 13 the system shows what was copied.
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) snackbar.showSnackbar(copied)
                    }
                },
                enabled = address != null,
            ) {
                Icon(
                    painterResource(R.drawable.ic_content_copy),
                    contentDescription = null,
                    Modifier.padding(end = 8.dp).size(18.dp),
                )
                Text(stringResource(R.string.copy_address))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.close)) } },
        title = { Text(stringResource(R.string.newsletter_address_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectionContainer {
                    Text(
                        model.emailAddressError ?: model.emailAddress ?: stringResource(R.string.loading),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                Text(stringResource(R.string.newsletter_address_note))
            }
        },
    )
}

private val ContentList.title
    get() = when (this) {
        ContentList.FEED -> R.string.feed
        ContentList.READS -> R.string.reads
    }

private val Kind.title
    get() = when (this) {
        Kind.RSS -> R.string.rss
        Kind.SOCIAL -> R.string.social
        Kind.NEWSLETTERS -> R.string.newsletters
    }

private val Kind.addTitle
    get() = when (this) {
        Kind.RSS -> R.string.add_feed
        Kind.SOCIAL -> R.string.add_account
        Kind.NEWSLETTERS -> R.string.add_newsletter
    }

private val Kind.emptyTitle
    get() = when (this) {
        Kind.RSS -> R.string.no_rss_feeds
        Kind.SOCIAL -> R.string.no_social_accounts
        Kind.NEWSLETTERS -> R.string.no_newsletters
    }

private val Kind.icon
    get() = when (this) {
        Kind.RSS -> R.drawable.ic_rss_feed
        Kind.SOCIAL -> R.drawable.ic_group
        Kind.NEWSLETTERS -> R.drawable.ic_mail
    }
