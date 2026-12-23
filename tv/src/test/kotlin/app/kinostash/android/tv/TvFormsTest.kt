package app.kinostash.android.tv

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import app.kinostash.android.Core
import app.kinostash.android.Settled
import app.kinostash.android.ui.KinostashTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** On a TV the keyboard is in front of a form's button: its ✓ does the same, without going there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvFormsTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun anAddonsLink() {
        val server = java.net.ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) runCatching {
                server.accept().use { c ->
                    val lines = c.getInputStream().bufferedReader(); while (!lines.readLine().isNullOrEmpty()) Unit
                    val said = """{"id":"forms.tv","name":"Forms test","version":"1.0.0","resources":["stream"],"types":["movie"],"catalogs":[]}"""
                    c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${said.length}\r\nConnection: close\r\n\r\n$said".toByteArray())
                }
            }.onFailure { return@thread }
        }
        try {
            var closed = false
            rule.setContent { KinostashTheme { AddAddonPanel { closed = true } } }
            rule.onNode(hasSetTextAction()).performTextInput("http://127.0.0.1:${server.localPort}/manifest.json")
            rule.onNode(hasSetTextAction()).performImeAction()
            val end = System.currentTimeMillis() + 10_000
            while (!closed && System.currentTimeMillis() < end) { rule.waitForIdle(); Thread.sleep(50) }
            assertTrue("the addon is there", Core.addons.addons.value.any { it.id == "forms.tv" })
            assertTrue("and the panel is closed", closed)
        } finally { server.close() }
    }
}
