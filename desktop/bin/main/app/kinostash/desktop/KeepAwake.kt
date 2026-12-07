package app.kinostash.desktop

import com.sun.jna.Native
import com.sun.jna.win32.StdCallLibrary
import java.util.concurrent.Executors

/**
 * Keeps the display on (and the PC from sleeping) while a video plays.
 * Windows: SetThreadExecutionState, from one dedicated thread (the request belongs to the thread
 * that makes it).
 */
object KeepAwake {
    private val isWindows = System.getProperty("os.name").lowercase().contains("win")
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "keep-awake").apply { isDaemon = true } }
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
            }
        }
    }
}
