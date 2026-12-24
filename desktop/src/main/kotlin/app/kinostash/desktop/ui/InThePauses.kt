package app.kinostash.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.layout.PrefetchRequest
import androidx.compose.foundation.lazy.layout.PrefetchRequestScope
import androidx.compose.foundation.lazy.layout.PrefetchScheduler
import java.awt.EventQueue

/**
 * Puts together what comes next in a list, between one frame and the next. (Compose has this on Android only so far: here, a row of
 * posters was made in the very frame in which it came in sight.) All of it on the window's own thread.
 */
@OptIn(ExperimentalFoundationApi::class)
class InThePauses : PrefetchScheduler {
    private val waiting = ArrayDeque<PrefetchRequest>()
    private var tries = 0
    private var until = 0L
    private val scope = object : PrefetchRequestScope { override fun availableTimeNanos() = (until - System.nanoTime()).coerceAtLeast(0) }
    private val later = javax.swing.Timer(FRAME_MS) { work() }.apply { isRepeats = false }

    override fun schedulePrefetch(prefetchRequest: PrefetchRequest) {
        waiting.addLast(prefetchRequest)
        if (waiting.size == 1) EventQueue.invokeLater(::work) // (when the frame that's being made is done)
    }

    private fun work() {
        // What doesn't fit into a pause gets a longer one with each try: it's better late than in the frame in which it's needed.
        until = System.nanoTime() + PAUSE_NS * ++tries
        while (true) {
            val next = waiting.firstOrNull() ?: break
            if (scope.availableTimeNanos() == 0L || runCatching { with(next) { scope.execute() } }.getOrDefault(false)) return later.restart()
            waiting.removeFirst(); tries = 1
        }
        tries = 0
    }

    companion object {
        /** For all lists from now on. */
        fun use(on: Boolean = true) { app.kinostash.android.ui.pauses = if (on) InThePauses() else null }

        private const val FRAME_MS = 16
        /** About half a frame: the other half is for the frame itself. */
        private const val PAUSE_NS = 8_000_000L
    }
}
