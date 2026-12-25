package com.cairnapp.cairnreader.support

import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * Waits until [condition] holds, checking every few milliseconds of real time; fails if it does not
 * within 10 seconds. For state a model changes from its own coroutines.
 */
suspend fun eventually(condition: suspend () -> Boolean) {
    withContext(Dispatchers.Default) {
        try {
            withTimeout(10.seconds) {
                while (!condition()) delay(5.milliseconds)
            }
        } catch (e: TimeoutCancellationException) {
            throw AssertionError("Condition not met within 10 seconds", e)
        }
    }
}

/** Runs [block] and returns the [E] it threw; fails when it threw nothing. */
suspend inline fun <reified E : Throwable> assertThrows(block: suspend () -> Any?): E {
    try {
        val _ = block()
    } catch (e: Throwable) {
        if (e is E) return e
        throw e
    }
    throw AssertionError("Expected ${E::class.simpleName}")
}

/** Gives `Dispatchers.Main` (and so `viewModelScope`) a dispatcher that runs a coroutine at once. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule : TestWatcher() {
    override fun starting(description: Description) = Dispatchers.setMain(UnconfinedTestDispatcher())
    override fun finished(description: Description) = Dispatchers.resetMain()
}

/**
 * Runs a test of a screen's model on one thread that is also `Dispatchers.Main`, in real time, as in
 * the app: the model's own coroutines take turns with the test. Whatever [test] launched and left
 * running is cancelled at the end.
 */
@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
fun runOnMain(test: suspend CoroutineScope.() -> Unit) = newSingleThreadContext("main").use { main ->
    Dispatchers.setMain(main)
    try {
        runBlocking(main) {
            test()
            coroutineContext.cancelChildren()
        }
    } finally {
        Dispatchers.resetMain()
    }
}
