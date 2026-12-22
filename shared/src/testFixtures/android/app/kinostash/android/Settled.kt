package app.kinostash.android

import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import org.junit.rules.ExternalResource
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * Lets what Compose still has planned at the end of a test happen. Between tests it would be dropped,
 * and the screens of all the tests after it would wait for it forever. Goes around all the other
 * rules: `@get:Rule(order = -2)` (they have -1 unless they say so).
 */
class Settled : ExternalResource() {
    /** The app's state may be written before there's a screen that passes it on (drawing the first one does). The tests' clock would wait for that. */
    override fun before() = Snapshot.sendApplyNotifications()

    override fun after() = repeat(6) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }
}
