package app.kinostash.android.downloads

import app.kinostash.android.Core

/**
 * An optional cap on how fast downloads go, all of them together, so they leave room for
 * someone else watching or working on the same connection. Off by default.
 */
object SpeedLimit {
    /** The choices offered in Settings, in bytes per second (0 = no limit). */
    val CHOICES = listOf(0L, 1L shl 20, 2L shl 20, 5L shl 20, 10L shl 20)

    private val prefs by lazy { Core.platform.prefs("downloads") }

    /** The cap in bytes per second; 0 for none. */
    var bytesPerSec: Long
        get() = cached ?: runCatching { prefs.getLong("speed_limit", 0L) }.getOrDefault(0L).coerceAtLeast(0).also { cached = it }
        set(v) { val c = v.coerceAtLeast(0); cached = c; prefs.edit().putLong("speed_limit", c).apply(); bucket.reset() }

    @Volatile private var cached: Long? = null

    fun label(bps: Long): String = if (bps <= 0) "No limit" else "${bps shr 20} MB/s"

    internal val bucket = Bucket { bytesPerSec }

    /** Called after reading [n] bytes; waits as long as needed to stay under the cap. */
    fun take(n: Int) = bucket.take(n)

    /**
     * A token bucket shared by every connection. [rate] is read each time, so changing the
     * limit applies straight away. Holds at most one second's worth, so bursts stay short.
     */
    class Bucket(
        private val now: () -> Long = System::nanoTime,
        private val sleep: (Long) -> Unit = { Thread.sleep(it) },
        private val rate: () -> Long,
    ) {
        private var tokens = 0.0
        private var last = 0L

        fun reset() = synchronized(this) { last = 0L; tokens = 0.0 }

        fun take(n: Int) {
            val wait = synchronized(this) {
                val r = rate()
                if (r <= 0) { last = 0L; return }
                val t = now()
                tokens = if (last == 0L) r.toDouble() else minOf(r.toDouble(), tokens + (t - last) / 1e9 * r)
                last = t
                tokens -= n
                if (tokens >= 0) 0L else (-tokens / r * 1000).toLong()
            }
            if (wait > 0) sleep(wait)
        }
    }
}
