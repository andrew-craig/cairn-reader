package com.cairnapp.cairnreader.features.main

import androidx.compose.runtime.mutableStateOf
import androidx.navigation3.runtime.NavBackStack
import com.cairnapp.cairnreader.support.storedArticle
import org.junit.Assert.assertEquals
import org.junit.Test

class MainNavigationTests {
    private val navigation = MainNavigation(
        mutableStateOf(MainTab.READS), MainTab.entries.associateWith { NavBackStack(Route.Root(it)) },
    )
    private val reads = Route.Root(MainTab.READS)
    private val you = Route.Root(MainTab.YOU)

    private fun stack(tab: MainTab) = navigation.stack(tab).toList()

    @Test
    fun navigatePushesOnTheSelectedTab() {
        navigation.select(MainTab.YOU)
        navigation.navigate(from = you, Route.Bookmarks)

        assertEquals(listOf(you, Route.Bookmarks), stack(MainTab.YOU))
        assertEquals(listOf(reads), stack(MainTab.READS))
    }

    /** Two quick taps land on the list before the first one's screen covers it. */
    @Test
    fun navigateFromACoveredScreenDoesNothing() {
        navigation.navigate(from = reads, Route.Article(storedArticle("a1")))
        navigation.navigate(from = reads, Route.Article(storedArticle("a2")))

        assertEquals(listOf(reads, Route.Article(storedArticle("a1"))), stack(MainTab.READS))
    }

    @Test
    fun anArticleIsPushedWithoutItsBody() {
        navigation.navigate(from = reads, Route.Article(storedArticle("a1").copy(content = "<p>Body</p>")))

        assertEquals(Route.Article(storedArticle("a1")), navigation.top)
    }

    @Test
    fun backPopsThenReturnsToReads() {
        navigation.select(MainTab.YOU)
        navigation.navigate(from = you, Route.Account)

        navigation.back()
        assertEquals(you, navigation.top)
        navigation.back()
        assertEquals(reads, navigation.top)
    }

    @Test
    fun selectingTheShownTabGoesToItsRootAndAnotherKeepsItsStack() {
        navigation.navigate(from = reads, Route.Article(storedArticle("a1")))
        navigation.select(MainTab.YOU)
        navigation.select(MainTab.READS)
        assertEquals(2, stack(MainTab.READS).size)

        navigation.select(MainTab.READS)
        assertEquals(listOf(reads), stack(MainTab.READS))
    }
}
