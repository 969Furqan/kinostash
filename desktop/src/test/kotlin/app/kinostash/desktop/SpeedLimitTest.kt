package app.kinostash.desktop

import app.kinostash.android.downloads.SpeedLimit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedLimitTest {
    private var t = 1_000_000_000L
    private var slept = 0L
    private var rate = 1_000_000L
    private val b = SpeedLimit.Bucket(now = { t }, sleep = { ms -> slept += ms; t += ms * 1_000_000 }, rate = { rate })

    @Test fun keepsToTheRateOverTime() {
        // 10 MB at 1 MB/s: about 9 s of waiting (the first second's worth is allowed at once).
        repeat(40) { b.take(250_000) }
        assertTrue("slept $slept", slept in 8_900..9_100)
    }

    @Test fun noLimitNeverWaits() {
        rate = 0
        repeat(100) { b.take(1_000_000) }
        assertEquals(0L, slept)
    }

    @Test fun idleTimeDoesNotBankMoreThanASecond() {
        b.take(1)
        t += 60_000_000_000L // a minute idle
        repeat(8) { b.take(250_000) } // 2 MB: 1 s of saved allowance, then 1 s of waiting
        assertTrue("slept $slept", slept in 900..1_100)
    }
}
