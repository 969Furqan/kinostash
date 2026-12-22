package app.kinostash.android.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Takes what other apps send (links and messages shared with Kinostash, selected words, stremio: and magnet: links) to the main page. */
class LinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent.action) {
            // Shared from another app: a link or a message, and often the page's name with it.
            Intent.ACTION_SEND -> Incoming.open(
                intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty(),
                intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString() ?: intent.getCharSequenceExtra(Intent.EXTRA_TITLE)?.toString(),
            )
            // Words selected in another app.
            Intent.ACTION_PROCESS_TEXT -> Incoming.open(intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty())
            // stremio:// links (a title, or an addon to add) and magnets (a copy of a title).
            Intent.ACTION_VIEW -> intent.dataString?.let { Incoming.open(it) }
        }
        startActivity(MainActivity.intent(this))
        finish()
    }
}
