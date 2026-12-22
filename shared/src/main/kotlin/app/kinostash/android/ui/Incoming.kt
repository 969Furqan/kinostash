package app.kinostash.android.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.kinostash.android.Core
import app.kinostash.android.data.Connectivity
import app.kinostash.android.data.TitleFinder
import app.kinostash.android.data.TitleLinks
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What another app sent to Kinostash (a link or message shared with it, selected words, a Stremio link), until its title is open. */
object Incoming {
    /** [text], and the line the other app sent along with it (a browser: the page's name). */
    class Item(val text: String, val subject: String?)

    var item by mutableStateOf<Item?>(null)
        private set

    fun open(text: String, subject: String? = null) { item = Item(text, subject) }
    fun done() { item = null }

    private val prefs get() = Core.device.prefs("incoming")

    /** Someone else is going to use the app, so it restarts: open this for them. */
    fun keepForRestart() {
        val i = item ?: return
        prefs.edit().putString("text", i.text).putString("subject", i.subject).putLong("at", System.currentTimeMillis()).commit()
    }

    /** What was kept a moment ago, once. */
    fun restore() {
        val text = prefs.getString("text", null) ?: return
        val recent = System.currentTimeMillis() - prefs.getLong("at", 0) in 0..2 * 60_000L
        val subject = prefs.getString("subject", null)
        prefs.edit().clear().apply()
        if (recent && item == null) open(text, subject)
    }
}

/** Finds the title in what another app sent and opens it with [onTitle]; [onWords] gets its name when that's all there is. */
@Composable
fun IncomingHost(onTitle: (TitleFinder.Title) -> Unit, onWords: (String) -> Unit) {
    val item = Incoming.item ?: return
    val clue = remember(item) { TitleLinks.read(item.text, item.subject) }
    var none by remember(item) { mutableStateOf(if (clue == null) TitleFinder.None(TitleFinder.Why.NO_TITLE) else null) }
    var attempt by remember(item) { mutableIntStateOf(0) }
    var slow by remember(item, attempt) { mutableStateOf(false) }
    LaunchedEffect(item, attempt) {
        ProfileGate.decideOnce()
        snapshotFlow { ProfileGate.show }.first { !it } // who's watching comes first
        if (clue == null || none != null) return@LaunchedEffect
        launch { delay(400); slow = true } // most are found before a dialog would be read
        when (val found = TitleFinder.find(clue)) {
            is TitleFinder.Title -> { Incoming.done(); onTitle(found) }
            is TitleFinder.Words -> { Incoming.done(); onWords(found.text) }
            is TitleFinder.None -> if (found.why == TitleFinder.Why.ADDON && clue.addon != null) { Incoming.done(); installFromLink(clue.addon) } else none = found
        }
    }
    val again: () -> Unit = { none = null; attempt++ }
    OnReconnect { if (none?.why == TitleFinder.Why.NO_ANSWER) again() }
    if (ProfileGate.show) return
    val n = none
    if (n != null) {
        val online by Connectivity.online.collectAsState()
        val (head, body) = StreamsNotice.noTitle(n, online)
        AlertDialog(
            onDismissRequest = Incoming::done, containerColor = Surface1,
            title = { Text(head) }, text = { Text(body, color = Muted) },
            confirmButton = {
                if (n.why == TitleFinder.Why.NO_ANSWER) TextButton(onClick = again) { Text("Try again", color = Accent, maxLines = 1) }
                else TextButton(onClick = { Incoming.done(); onWords("") }) { Text("Search", color = Accent, maxLines = 1) }
            },
            dismissButton = { TextButton(onClick = Incoming::done) { Text("Close", color = Muted, maxLines = 1) } },
        )
    } else if (slow) AlertDialog(
        onDismissRequest = Incoming::done, containerColor = Surface1,
        title = { Text("Finding the title…") },
        text = { LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp), color = Accent, trackColor = Surface2) },
        confirmButton = { TextButton(onClick = Incoming::done) { Text("Cancel", color = Muted, maxLines = 1) } },
    )
}

/** An addon's link was opened or shared: add it, and say how that went. */
fun installFromLink(url: String) {
    Core.appScope.launch {
        val addon = runCatching { Core.addons.install(url) }.getOrNull()
        Core.platform.toast(if (addon != null) "Added ${addon.name}" else "Couldn't install that addon")
    }
}
