package app.kinostash.desktop

import androidx.compose.ui.test.junit4.ComposeContentTestRule

/**
 * Until [ok], or a failure after 15 seconds. (The test library's own waitUntil never gives up on the desktop: it
 * makes the message, but doesn't throw it. A test that should fail would hang there for good.)
 */
fun ComposeContentTestRule.until(what: String, ok: () -> Boolean) {
    val end = System.nanoTime() + 15_000_000_000L
    while (true) {
        waitForIdle()
        if (runCatching(ok).getOrDefault(false)) return
        if (System.nanoTime() > end) throw AssertionError("Never: $what")
        Thread.sleep(10)
    }
}
