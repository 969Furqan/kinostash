package app.kinostash.android.update

/**
 * How a release version ("0.21.92", "1.0.0") becomes the numbers installers compare. Mirrored in
 * app/build.gradle.kts (Android versionCode) and desktop/build.gradle.kts (Windows MSI version),
 * which can't use this code directly; VersionCodesTest keeps them in step.
 *
 * Both must only ever go up, or Android/Windows refuse the update as a downgrade:
 * - Android: major·1,000,000 + minor·1,000 + patch (the old ·100 scheme collided at patch 100:
 *   0.21.100 and 0.22.0 were both 2200).
 * - Windows: (major+1).minor.patch. 0.x releases were already installed as "1.x.y", so 1.0.0 has to
 *   be 2.0.0 to count as newer.
 */
object VersionCodes {
    private fun parts(v: String) = (v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 } + listOf(0, 0, 0)).take(3)

    fun android(version: String): Int = parts(version).let { (a, b, c) -> a * 1_000_000 + b.coerceAtMost(999) * 1_000 + c.coerceAtMost(999) }

    fun windows(version: String): String = parts(version).let { (a, b, c) -> "${a + 1}.$b.$c" }
}
