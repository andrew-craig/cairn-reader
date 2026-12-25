package com.cairnapp.cairnreader.app

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Runs the signed-in user's `Sync` when the app comes back to the foreground and, in the
 * foreground, when the device comes back online. iOS does this in `RootView`; here it is outside the
 * UI, on the process's [lifecycle], because an activity also restarts for a rotation.
 */
class SyncTrigger(
    private val isOnline: StateFlow<Boolean>,
    private val lifecycle: Lifecycle,
    private val runSync: () -> Unit,
) {
    fun start(scope: CoroutineScope) {
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (runsSync(event)) runSync()
        })
        scope.launch {
            var wasOnline = isOnline.value
            isOnline.collect { isOnline ->
                // In the background the return to the foreground does it.
                val isForeground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                if (runsSync(wasOnline, isOnline) && isForeground) runSync()
                wasOnline = isOnline
            }
        }
    }

    companion object {
        /** Sync runs on a transition to online, never because the device merely is online. */
        fun runsSync(wasOnline: Boolean, isOnline: Boolean): Boolean = !wasOnline && isOnline

        /** Sync runs on a transition to the foreground, never because the app merely is there. */
        fun runsSync(event: Lifecycle.Event): Boolean = event == Lifecycle.Event.ON_START
    }
}
