package app.kinostash.android.server

import kotlinx.coroutines.delay

/**
 * Feels the streaming server's pulse while somebody needs it. It's one program that does one thing at a time: stuck at one torrent, it
 * doesn't answer anyone any more, and films and downloads would stand still for minutes. Then it's started afresh.
 */
object Pulse {
    /** Asks [there] again and again, until it's cancelled. No answer several times in a row: [revive]. */
    suspend fun watch(everyMs: Long = EVERY_MS, there: suspend () -> Boolean, revive: suspend () -> Unit) {
        var missed = 0
        while (true) {
            delay(if (missed == 0) everyMs else everyMs / 10)
            if (there()) missed = 0 else if (++missed == MISSED) { missed = 0; revive() }
        }
    }

    const val EVERY_MS = 5_000L
    /** It has this long to answer. (A slow phone has it think for a second or two at times.) */
    const val WAIT_MS = 7_000
    /** Once isn't enough: after a sleep the time is over before it could say anything. */
    const val MISSED = 2
}
