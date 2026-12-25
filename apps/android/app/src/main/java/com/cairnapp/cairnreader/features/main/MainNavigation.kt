package com.cairnapp.cairnreader.features.main

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSerializable
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.serialization.NavBackStackSerializer

/** The selected tab and one back stack per tab, each kept while another tab is shown. */
class MainNavigation(selection: MutableState<MainTab>, private val stacks: Map<MainTab, NavBackStack<Route>>) {
    var selection by selection
        private set

    fun stack(tab: MainTab): NavBackStack<Route> = stacks.getValue(tab)

    val top: Route get() = stack(selection).last()

    /** Shows [tab]; selecting the tab already shown goes back to its root. */
    fun select(tab: MainTab) {
        if (tab == selection) stack(tab).run { while (size > 1) removeAt(lastIndex) }
        selection = tab
    }

    /** Pushes [route] from [from]. A second tap while [from] is already leaving does nothing. */
    fun navigate(from: Route, route: Route) {
        if (from != top) return
        stack(selection) += if (route is Route.Article) Route.Article(route.article.copy(content = null)) else route
    }

    /** Pops the screen shown; from another tab's root, goes back to Reads. */
    fun back() {
        val stack = stack(selection)
        if (stack.size > 1) stack.removeAt(stack.lastIndex) else selection = MainTab.READS
    }
}

/** Opens on Reads; survives rotation and process death. */
@Composable
fun rememberMainNavigation(): MainNavigation {
    val selection = rememberSaveable { mutableStateOf(MainTab.READS) }
    val stacks = MainTab.entries.associateWith { tab ->
        rememberSerializable(serializer = NavBackStackSerializer(Route.serializer())) {
            NavBackStack(Route.Root(tab))
        }
    }
    return remember { MainNavigation(selection, stacks) }
}
