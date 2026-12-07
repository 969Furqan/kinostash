package app.kinostash.desktop

import com.sun.jna.Native
import com.sun.jna.win32.StdCallLibrary
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Keeps the display on (and the PC from sleeping) while a video plays.
 * Windows: SetThreadExecutionState, from one dedicated thread (the request belongs to the thread
 * that makes it). Linux: tells the screensaver there's activity every 30 seconds.
 */
object KeepAwake {
    private val isWindows = System.getProperty("os.name").lowercase().contains("win")
    private val thread = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "keep-awake").apply { isDaemon = true } }
    private var linuxTask: ScheduledFuture<*>? = null
    @Volatile private var on = false

    @Suppress("FunctionName")
    private interface Kernel32 : StdCallLibrary {
        fun SetThreadExecutionState(flags: Int): Int
    }
    private val kernel32: Kernel32? by lazy { if (isWindows) runCatching { Native.load("kernel32", Kernel32::class.java) }.getOrNull() else null }

    private const val ES_CONTINUOUS = 0x80000000.toInt()
    private const val ES_SYSTEM_REQUIRED = 0x00000001
    private const val ES_DISPLAY_REQUIRED = 0x00000002

    fun set(awake: Boolean) {
        if (awake == on) return
        on = awake
        thread.execute {
            if (isWindows) {
                runCatching {
                    kernel32?.SetThreadExecutionState(if (awake) ES_CONTINUOUS or ES_SYSTEM_REQUIRED or ES_DISPLAY_REQUIRED else ES_CONTINUOUS)
                }
            } else {
                linuxTask?.cancel(false); linuxTask = null
                if (awake) linuxTask = thread.scheduleAtFixedRate({
                    runCatching { ProcessBuilder("xdg-screensaver", "reset").redirectErrorStream(true).start().waitFor(5, TimeUnit.SECONDS) }
                }, 0, 30, TimeUnit.SECONDS)
            }
        }
    }
}
