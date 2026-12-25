package com.cairnapp.cairnreader.features.main

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.NavKey
import com.cairnapp.cairnreader.app.SessionModel
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.features.about.AboutScreen
import com.cairnapp.cairnreader.features.account.AccountScreen
import com.cairnapp.cairnreader.features.bookmarks.BookmarksScreen
import com.cairnapp.cairnreader.features.reader.ReaderScreen
import com.cairnapp.cairnreader.features.subscriptions.SubscriptionListModel
import com.cairnapp.cairnreader.features.subscriptions.SubscriptionListScreen
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.services.Connectivity
import com.cairnapp.cairnreader.services.SystemService
import kotlinx.serialization.Serializable

/**
 * Every destination a tab's back stack can hold above its root, typed in one place. The article
 * route carries the [Article] value only, never a list or an index.
 *
 * Saved with the activity's state, so an article is stored without its body ([MainNavigation]
 * drops it): the system limits that state to about 1 MB.
 */
@Serializable
sealed interface Route : NavKey {
    /** The root of [tab]'s back stack. */
    @Serializable
    data class Root(val tab: MainTab) : Route

    @Serializable
    data class Article(val article: com.cairnapp.cairnreader.models.Article) : Route

    @Serializable
    data object Bookmarks : Route

    @Serializable
    data object Account : Route

    @Serializable
    data object About : Route

    @Serializable
    data object Rss : Route

    @Serializable
    data object Social : Route

    @Serializable
    data object Newsletters : Route
}

/**
 * The screen for each route above a tab's root, shared by every tab's back stack. [nextArticle] is
 * the root screen's `article(after)`, for the reader's Next article; null where there is none.
 */
@Composable
fun RouteDestination(
    route: Route,
    session: UserSession,
    sessionModel: SessionModel,
    connectivity: Connectivity,
    systemService: SystemService,
    nextArticle: ((String) -> Article?)?,
    onNavigate: (Route) -> Unit,
    onBack: () -> Unit,
) {
    when (route) {
        is Route.Root -> error("A tab's root is MainTabs' own")
        is Route.Article -> ReaderScreen(route.article, session, connectivity, nextArticle, onBack)
        Route.Bookmarks -> BookmarksScreen(session, onNavigate, onBack)
        Route.Account -> AccountScreen(sessionModel, onBack)
        Route.About -> AboutScreen(systemService, onBack)
        Route.Rss -> SubscriptionListScreen(session, connectivity, SubscriptionListModel.Kind.RSS, onBack)
        Route.Social -> SubscriptionListScreen(session, connectivity, SubscriptionListModel.Kind.SOCIAL, onBack)
        Route.Newsletters ->
            SubscriptionListScreen(session, connectivity, SubscriptionListModel.Kind.NEWSLETTERS, onBack)
    }
}
