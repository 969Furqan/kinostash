package app.kinostash.android.data

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import app.kinostash.android.Core
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * How long it takes from the tap on the icon until there's something to see, step by step (in milliseconds since the app
 * was started). Only said to whoever asks, which the checks on real devices do: Android's log with
 * `setprop log.tag.KinostashStart DEBUG`, on Windows the file named by KINOSTASH_TIMES.
 */
object StartTimes {
    private val steps = ConcurrentLinkedQueue<String>()
    @Volatile private var over = false

    fun step(name: String, at: Long = Core.device.sinceStart()) { if (!over) steps += "$name $at" }

    /** Home shows posters. */
    fun posters() {
        if (over) return
        step("posters"); over = true
        Core.device.started(steps.joinToString(", "))
    }
}

/** Put with the first thing of its kind that Home shows ([posters], or a step of its own): two frames later it's on the screen. */
@Composable
fun FirstSight(step: String? = null) {
    LaunchedEffect(Unit) { withFrameNanos {}; withFrameNanos {}; if (step == null) StartTimes.posters() else StartTimes.step(step) }
}
