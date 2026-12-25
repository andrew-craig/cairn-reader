package com.cairnapp.cairnreader.app

import androidx.lifecycle.Lifecycle.State
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sync cases of iOS's RootViewTests, against the process's lifecycle. */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncTriggerTests {
    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }
    private val lifecycle = owner.lifecycle
    private val isOnline = MutableStateFlow(true)
    private var runs = 0

    private fun start(block: () -> Unit) = runTest(UnconfinedTestDispatcher()) {
        lifecycle.currentState = State.CREATED
        SyncTrigger(isOnline, lifecycle) { runs += 1 }.start(backgroundScope)
        block()
    }

    @Test
    fun syncRunsOnAnOfflineToOnlineTransition() = start {
        lifecycle.currentState = State.RESUMED
        runs = 0

        isOnline.value = false
        assertEquals(0, runs)
        isOnline.value = true
        assertEquals(1, runs)
    }

    @Test
    fun syncDoesNotRunForAnUnchangedOrLostConnection() {
        assertFalse(SyncTrigger.runsSync(wasOnline = true, isOnline = true))
        assertFalse(SyncTrigger.runsSync(wasOnline = true, isOnline = false))
        assertTrue(SyncTrigger.runsSync(wasOnline = false, isOnline = true))
    }

    @Test
    fun syncRunsOnABackgroundToForegroundTransition() = start {
        lifecycle.currentState = State.RESUMED
        assertEquals(1, runs)

        lifecycle.currentState = State.CREATED
        assertEquals(1, runs)
        lifecycle.currentState = State.RESUMED
        assertEquals(2, runs)
    }

    /** Another window over the app, or a dialog: it never left the foreground. */
    @Test
    fun syncDoesNotRunOnAPauseAndResume() = start {
        lifecycle.currentState = State.RESUMED
        lifecycle.currentState = State.STARTED
        lifecycle.currentState = State.RESUMED
        assertEquals(1, runs)
    }

    /** The return to the foreground runs it, once. */
    @Test
    fun syncDoesNotRunInTheBackground() = start {
        isOnline.value = false
        isOnline.value = true
        assertEquals(0, runs)
        lifecycle.currentState = State.STARTED
        assertEquals(1, runs)
    }
}
