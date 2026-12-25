package com.cairnapp.cairnreader.services

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.support.context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(AndroidJUnit4::class)
class ConnectivityTests {
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    private fun internet(): NetworkCapabilities = ShadowNetworkCapabilities.newInstance().also {
        shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    @Test
    fun aNetworkWithInternetIsOnline() {
        assertTrue(Connectivity.isOnline(internet()))
    }

    @Test
    fun aNetworkWithoutInternetIsOffline() {
        assertFalse(Connectivity.isOnline(ShadowNetworkCapabilities.newInstance()))
    }

    @Test
    fun followsTheDefaultNetwork() {
        val connectivity = Connectivity(context)
        assertTrue(connectivity.isOnline.value)
        val network = manager.activeNetwork!!

        shadowOf(manager).networkCallbacks.forEach { it.onLost(network) }
        assertFalse(connectivity.isOnline.value)

        shadowOf(manager).networkCallbacks.forEach { it.onCapabilitiesChanged(network, internet()) }
        assertTrue(connectivity.isOnline.value)
    }

    /** The system does not call back while there is no network to report. */
    @Test
    fun startsOfflineWithoutANetwork() {
        shadowOf(manager).setDefaultNetworkActive(false)
        shadowOf(manager).setActiveNetworkInfo(null)
        assertFalse(Connectivity(context).isOnline.value)
    }
}
