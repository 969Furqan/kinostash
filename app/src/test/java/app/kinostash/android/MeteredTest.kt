package app.kinostash.android

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo

/** What counts as mobile data on a phone, also through a VPN. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MeteredTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val cm get() = app.getSystemService(ConnectivityManager::class.java)
    private val phone by lazy { AndroidPlatform(app) }

    private fun caps(vararg transports: Int, free: Boolean, forNow: Boolean = false): NetworkCapabilities = ShadowNetworkCapabilities.newInstance().also { c ->
        transports.forEach { shadowOf(c).addTransportType(it) }
        shadowOf(c).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET); shadowOf(c).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        if (free) shadowOf(c).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) else shadowOf(c).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        if (forNow) shadowOf(c).addCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED)
    }

    /** The phone's connection is [now]; with a VPN, [below] is what that goes through. */
    private fun on(now: NetworkCapabilities?, below: NetworkCapabilities? = null) {
        shadowOf(cm).clearAllNetworks()
        val main: Network = ShadowNetwork.newInstance(100)
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(cm).addNetwork(main, info); shadowOf(cm).setActiveNetworkInfo(info)
        cm.activeNetwork?.let { shadowOf(cm).setNetworkCapabilities(it, now) }
        if (below != null) { val b = ShadowNetwork.newInstance(7); shadowOf(cm).addNetwork(b, info); shadowOf(cm).setNetworkCapabilities(b, below) }
    }
    private fun says() = listOf(phone.isMetered(), phone.isUnmetered())

    private val wifi = NetworkCapabilities.TRANSPORT_WIFI; private val cell = NetworkCapabilities.TRANSPORT_CELLULAR; private val vpn = NetworkCapabilities.TRANSPORT_VPN

    @Test fun whatCounts() {
        on(caps(wifi, free = true)); assertEquals(listOf(false, true), says())
        on(caps(cell, free = false)); assertEquals(listOf(true, false), says()); assertEquals("mobile data", phone.meteredName)
        on(caps(wifi, free = false)); assertEquals("another phone's hotspot", listOf(true, false), says()); assertEquals("a metered connection", phone.meteredName)
        on(caps(cell, free = false, forNow = true)); assertEquals("the plan has no limit at the moment", listOf(false, true), says())
        on(null); assertEquals("no connection is neither", listOf(false, false), says())
    }

    @Test fun throughAVpn() {
        // Many VPNs leave it at "metered", whatever they go through.
        on(caps(vpn, wifi, free = false), below = caps(wifi, free = true)); assertEquals(listOf(false, true), says())
        on(caps(vpn, cell, free = false), below = caps(cell, free = false)); assertEquals(listOf(true, false), says())
        on(caps(vpn, wifi, free = false), below = caps(wifi, free = false)); assertEquals(listOf(true, false), says())
        on(caps(vpn, free = true), below = caps(wifi, free = true)); assertEquals(listOf(false, true), says())
    }
}
