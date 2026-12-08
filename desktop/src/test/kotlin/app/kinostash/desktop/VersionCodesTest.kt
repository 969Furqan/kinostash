package app.kinostash.desktop

import app.kinostash.android.update.VersionCodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VersionCodesTest {
    private val path = listOf("0.21.91", "0.21.92", "0.21.99", "0.21.100", "0.22.0", "0.99.0", "1.0.0", "1.0.1", "1.1.0", "2.0.0")

    @Test fun androidCodesOnlyGoUp() {
        path.zipWithNext().forEach { (a, b) -> assertTrue("$a -> $b", VersionCodes.android(b) > VersionCodes.android(a)) }
        assertTrue(VersionCodes.android("0.21.92") > 2191) // above the last code of the old scheme (0.21.91)
        assertEquals(1_000_000, VersionCodes.android("1.0.0"))
    }

    @Test fun windowsVersionsOnlyGoUp() {
        fun key(v: String) = v.split('.').map { it.toInt() }.let { (a, b, c) -> a * 1_000_000L + b * 1_000L + c }
        path.zipWithNext().forEach { (a, b) -> assertTrue("$a -> $b", key(VersionCodes.windows(b)) > key(VersionCodes.windows(a))) }
        assertEquals("1.21.91", VersionCodes.windows("0.21.91")) // what's installed today: unchanged
        assertEquals("2.0.0", VersionCodes.windows("1.0.0"))
    }

    @Test fun buildFilesUseTheSameRule() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "VERSION").exists() }
        assertTrue(File(root, "app/build.gradle.kts").readText().contains("vParts[0] * 1_000_000 + minOf(vParts[1], 999) * 1_000 + minOf(vParts[2], 999)"))
        assertTrue(File(root, "desktop/build.gradle.kts").readText().contains("p.getOrElse(0) { 0 } + 1"))
    }
}
