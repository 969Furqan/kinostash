package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.Connectivity
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class ConnectivityTest {
    @Test fun yourOwnNetworkDoesntNeedTheInternet() {
        listOf(
            "http://192.168.1.10/film.mkv", "http://10.0.0.5:8096/video", "http://172.16.4.1/a", "http://172.31.4.1/a", "http://127.0.0.1:11470/x/0",
            "http://nas:8096/x", "http://jellyfin.local/x", "https://media.lan:8920/x", "http://localhost/x", "http://[::1]:80/x", "http://[fe80::1]/x", "http://[fd12:3456::1]/x",
        ).forEach { assertTrue(it, Connectivity.onOwnNetwork(it)) }
        listOf(
            "https://v3-cinemeta.strem.io/manifest.json", "http://172.32.0.1/x", "http://172.15.0.1/x", "http://11.0.0.1/x", "http://192.169.1.1/x", "http://8.8.8.8/x",
            "https://10.example.com/x", "https://local.example/x", "http://[2606:4700::1111]/x", "magnet:?xt=urn:btih:abc", "", "rtmp://192.168.1.10/live",
        ).forEach { assertFalse(it, Connectivity.onOwnNetwork(it)) }
    }

    /** A server at home isn't there either while you're on no network at all. This device always is. */
    @Test fun butYourOwnNetworkHasToBeThere() = runBlocking {
        var network = false
        Core.init(object : TestPlatform("net") { override fun hasNetwork() = network })
        assertFalse(Connectivity.reachable("http://192.168.1.10/film.mkv"))
        assertTrue(Connectivity.reachable("http://127.0.0.1:11470/x/0")); assertTrue(Connectivity.reachable("http://localhost:8080/x"))
        network = true
        assertTrue(Connectivity.reachable("http://192.168.1.10/film.mkv"))
    }

    /** Names that can't be looked up can hang for half a minute. */
    @Test fun theCheckNeverHangs() = runBlocking {
        val began = System.nanoTime()
        fun client(answer: (String) -> List<InetAddress>) = OkHttpClient.Builder().dns(object : Dns { override fun lookup(hostname: String) = answer(hostname) }).build()
        assertFalse(Connectivity.anyAnswers(listOf("https://one.example/", "https://two.example/"), client { Thread.sleep(20_000); throw UnknownHostException(it) }, waitMs = 600))
        assertFalse(Connectivity.anyAnswers(listOf("https://one.example/", "https://two.example/"), client { throw UnknownHostException(it) }))
        assertTrue("took ${(System.nanoTime() - began) / 1_000_000} ms", System.nanoTime() - began < 3_000_000_000)
    }
}
