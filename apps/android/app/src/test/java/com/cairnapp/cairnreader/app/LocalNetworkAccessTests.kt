package com.cairnapp.cairnreader.app

import android.Manifest
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.services.ServerConfig
import com.cairnapp.cairnreader.support.InMemoryPreferences
import com.cairnapp.cairnreader.support.context
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Android only: iOS asks by itself. */
class LocalNetworkAccessTests {
    private val config = ServerConfig(InMemoryPreferences())

    private fun shouldAsk(url: String, vararg addresses: String) = runBlocking {
        LocalNetworkAccess(config) { addresses.map(InetAddress::getByName) }.shouldAsk(url)
    }

    @Test
    fun recognisesLocalAddresses() {
        val cases = mapOf(
            "10.0.0.5" to true,
            "172.16.0.1" to true,
            "172.31.255.1" to true,
            "192.168.1.20" to true,
            "169.254.1.1" to true,
            "fe80::1" to true,
            "fd12:3456::1" to true,
            "fc00::1" to true,
            "::ffff:192.168.1.2" to true,
            "8.8.8.8" to false,
            "172.15.0.1" to false,
            "172.32.0.1" to false,
            "192.169.0.1" to false,
            "2606:4700::1111" to false,
            // The device itself, which needs no permission.
            "127.0.0.1" to false,
            "::1" to false,
        )
        assertEquals(
            cases, cases.mapValues { (address, _) -> LocalNetworkAccess.isLocalNetwork(InetAddress.getByName(address)) },
        )
    }

    @Test
    fun aNameIsLocalByWhatItResolvesTo() {
        assertTrue(shouldAsk("https://cairn.example.com", "192.168.1.20"))
        assertTrue(shouldAsk("https://nas.lan:8443", "2606:4700::1111", "fd12::1"))
        assertFalse(shouldAsk("https://cairn.example.com", "203.0.113.5"))
        // Without a lookup, which itself needs the permission.
        assertTrue(shouldAsk("https://Cairn.LOCAL."))
    }

    @Test
    fun addressesInTheURLNeedNoLookup() = runBlocking {
        for (url in listOf("https://192.168.1.20", "https://[fd12::1]:8443")) {
            assertTrue(url, LocalNetworkAccess(config).shouldAsk(url))
        }
    }

    /** Asked again when it does resolve, as the device may have been offline. */
    @Test
    fun aFailedLookupIsNotLocal() = runBlocking {
        var isOnline = false
        val access = LocalNetworkAccess(config) {
            if (isOnline) listOf(InetAddress.getByName("10.0.0.5")) else throw UnknownHostException()
        }
        assertFalse(access.shouldAsk("https://nas.lan"))
        isOnline = true
        assertTrue(access.shouldAsk("https://nas.lan"))
        assertFalse(access.shouldAsk("https://nas.lan"))
    }

    @Test
    fun aSlowLookupIsNotLocal() = runBlocking {
        val answer = CountDownLatch(1)
        val access = LocalNetworkAccess(config, lookupTimeout = 20.milliseconds) {
            answer.await()
            listOf(InetAddress.getByName("10.0.0.5"))
        }
        assertFalse(access.shouldAsk("https://nas.lan"))
        answer.countDown()
    }
}

@RunWith(AndroidJUnit4::class)
class LocalNetworkPermissionTests {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val restoration = StateRestorationTester(compose)

    private val config = ServerConfig(InMemoryPreferences())
    private val lookups = CopyOnWriteArrayList<String>()
    private val access = LocalNetworkAccess(config) { host ->
        lookups += host
        listOf(InetAddress.getByName(if (host.endsWith("home.arpa")) "192.168.1.20" else "203.0.113.5"))
    }
    private var isOnline by mutableStateOf(true)

    /** The permissions asked for; every request is refused. */
    private val requested = mutableListOf<Any?>()
    private val refusing = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
            ) {
                requested += input
                val _ = dispatchResult(requestCode, false)
            }
        }
    }

    private fun setServer(url: String) = runBlocking { val _ = config.setURL(url) }

    private fun show() = restoration.setContent {
        val snackbar = remember { SnackbarHostState() }
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides refusing) {
            LocalNetworkPermission(access, isOnline, snackbar)
        }
        SnackbarHost(snackbar)
    }

    private fun waitForRequests(count: Int) {
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            requested.size == count
        }
        assertTrue(requested.all { it == Manifest.permission.ACCESS_LOCAL_NETWORK })
    }

    private fun waitForLookup(host: String) {
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            host in lookups
        }
        Thread.sleep(100)
        compose.waitForIdle()
    }

    @Test
    fun asksAtLaunchOncePerServerAndExplainsARefusal() {
        setServer("cairn.home.arpa")
        show()
        waitForRequests(1)
        compose.onNodeWithText("Cairn can’t reach your server until", substring = true).assertExists()

        isOnline = false
        compose.waitForIdle()
        isOnline = true
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(1, requested.size)

        setServer("other.home.arpa")
        waitForRequests(2)
    }

    @Test
    fun aPublicServerIsNeverAskedAbout() {
        show()
        waitForLookup("cairnreader.app")
        setServer("cairn.example.com")
        waitForLookup("cairn.example.com")

        assertEquals(emptyList<Any?>(), requested)
        compose.onAllNodesWithText("Cairn can’t", substring = true).fetchSemanticsNodes().let { assertEquals(0, it.size) }
    }

    @Test
    fun doesNotAskWhenAllowed() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        setServer("cairn.home.arpa")
        show()
        Thread.sleep(200)
        compose.waitForIdle()

        assertEquals(emptyList<Any?>(), requested)
    }

    /** Before Android 17 local addresses need no permission. */
    @Test
    @Config(sdk = [36])
    fun olderAndroidVersionsAreNotAsked() {
        setServer("cairn.home.arpa")
        show()
        Thread.sleep(200)
        compose.waitForIdle()

        assertEquals(emptyList<Any?>(), requested)
        assertEquals(emptyList<String>(), lookups)
    }
}
