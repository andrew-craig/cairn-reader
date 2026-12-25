package com.cairnapp.cairnreader.features.main

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.SessionModel
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.features.feed.FeedModel
import com.cairnapp.cairnreader.features.feed.FeedScreen
import com.cairnapp.cairnreader.features.reads.ReadsModel
import com.cairnapp.cairnreader.features.reads.ReadsScreen
import com.cairnapp.cairnreader.features.you.YouModel
import com.cairnapp.cairnreader.features.you.YouScreen
import com.cairnapp.cairnreader.services.Connectivity
import com.cairnapp.cairnreader.services.SystemService

/** The tabs, with an icon that is filled while the tab is selected. */
enum class MainTab(@StringRes val title: Int, @DrawableRes val icon: Int, @DrawableRes val selectedIcon: Int) {
    FEED(R.string.feed, R.drawable.ic_feed, R.drawable.ic_feed_fill),
    READS(R.string.reads, R.drawable.ic_read, R.drawable.ic_read_fill),
    YOU(R.string.you, R.drawable.ic_profile, R.drawable.ic_profile_fill),
}

/**
 * Feed, Reads and You, each with its own back stack. Created per signed-in user (see `RootView`).
 * The tabs' models live here, for the whole session; every other screen's live with its back stack
 * entry.
 */
@Composable
fun MainTabs(
    session: UserSession,
    sessionModel: SessionModel,
    connectivity: Connectivity,
    systemService: SystemService,
    navigation: MainNavigation = rememberMainNavigation(),
) {
    val feed = viewModel { FeedModel(session) }
    val reads = viewModel { ReadsModel(session) }
    val you = viewModel { YouModel(session.read) }
    val model = viewModel { MainTabsModel(session.outbox, you) }

    val entries = MainTab.entries.associateWith { tab ->
        key(tab) {
            rememberDecoratedNavEntries(
                navigation.stack(tab),
                listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                ),
            ) { route ->
                // The tab is part of the key: two stacks can hold the same screen.
                NavEntry(route, contentKey = "$tab/${if (route is Route.Article) route.article.id else route}") {
                    val onNavigate = { next: Route -> navigation.navigate(from = route, next) }
                    when (route) {
                        Route.Root(MainTab.FEED) -> FeedScreen(feed, onNavigate)
                        Route.Root(MainTab.READS) -> ReadsScreen(reads, session, connectivity, onNavigate)
                        Route.Root(MainTab.YOU) -> YouScreen(you, sessionModel, onNavigate)
                        else -> RouteDestination(
                            route, session, sessionModel, connectivity, systemService,
                            nextArticle = when (tab) {
                                MainTab.FEED -> feed::article
                                MainTab.READS -> reads::article
                                MainTab.YOU -> null
                            },
                            onNavigate,
                            // A second tap while the screen is already leaving does nothing.
                            onBack = { if (navigation.top == route) navigation.back() },
                        )
                    }
                }
            }
        }
    }

    NavigationSuiteScaffold(
        navigationItems = {
            for (tab in MainTab.entries) {
                val selected = tab == navigation.selection
                NavigationSuiteItem(
                    selected,
                    onClick = { navigation.select(tab) },
                    icon = { Icon(painterResource(if (selected) tab.selectedIcon else tab.icon), null) },
                    label = { Text(stringResource(tab.title)) },
                )
            }
        },
        // The reader has the whole screen.
        navigationSuiteType = if (navigation.top is Route.Article) {
            NavigationSuiteType.None
        } else {
            NavigationSuiteScaffoldDefaults.navigationSuiteType(currentWindowAdaptiveInfoV2())
        },
    ) {
        Box {
            NavDisplay(
                // Reads is under the other tabs: back from their roots returns to it.
                if (navigation.selection == MainTab.READS) {
                    entries.getValue(MainTab.READS)
                } else {
                    entries.getValue(MainTab.READS) + entries.getValue(navigation.selection)
                },
                onBack = navigation::back,
            )
            Rejection(model, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        }
    }
}

/** Tells the user what the server refused, over whichever screen is shown. */
@Composable
private fun Rejection(model: MainTabsModel, modifier: Modifier) {
    val host = remember { SnackbarHostState() }
    val message = model.rejectionMessage
    LaunchedEffect(message) {
        if (message != null) {
            host.showSnackbar(message)
            model.dismissRejection()
        }
    }
    SnackbarHost(host, modifier)
}
