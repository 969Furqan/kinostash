package app.kinostash.android.ui

/**
 * Voluntary support for the app. Nothing is shown anywhere until [PATREON_URL] is set; then a
 * "Support Kinostash" section appears in Settings → About and a quiet button in the "What's new"
 * dialog after an update. No pop-ups, no reminders.
 */
object Support {
    /** The Patreon page, e.g. "https://www.patreon.com/yourname". Empty hides every support link. */
    const val PATREON_URL = "https://www.patreon.com/furqanazhar"

    val enabled: Boolean get() = PATREON_URL.startsWith("https://")
}
