package app.kinostash.desktop

import app.kinostash.android.data.UniqueKeys
import org.junit.Assert.assertEquals
import org.junit.Test

class UniqueKeysTest {
    @Test fun repeatsAndBlanksBecomeUnique() {
        val keys = UniqueKeys.of(listOf("a", "b", "a", "", "", "a")) { it }
        assertEquals(listOf("a", "b", "a#2", "", "#2", "a#3"), keys)
        assertEquals(keys.size, keys.toSet().size)
    }
}
