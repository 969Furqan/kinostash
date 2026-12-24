package app.kinostash.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.Addon
import app.kinostash.android.data.Connectivity
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.TitleFinder
import app.kinostash.android.data.TitleLinks
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What another app sent to Kinostash (a link or message shared with it, selected words, a Stremio link), until its title is open. */
object Incoming {
    /** [text], and the line the other app sent along with it (a browser: the page's name); or the [title] itself. */
    class Item(val text: String, val subject: String?, val title: TitleFinder.Title? = null, /** This of it is to be played right away. */ val watch: String? = null, /** Or whatever is up in it by now. */ val goOn: Boolean = false)

    var item by appState { mutableStateOf<Item?>(null) }
        private set

    fun open(text: String, subject: String? = null) { item = Item(text, subject) }
    /** A title that's known, like the show of a "New episode" notification: nothing to look up. */
    fun openTitle(type: String, id: String, watch: String? = null, goOn: Boolean = false) { item = Item("stremio:///detail/$type/$id", null, TitleFinder.Title(MetaPreview(id, type, "", null, null)), watch, goOn) }
    /** The copies there are of [videoId]. */
    fun openCopies(type: String, id: String, videoId: String) { item = Item("stremio:///detail/$type/$id/$videoId", null, TitleFinder.Title(MetaPreview(id, type, "", null, null), videoId)) }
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
        item.title?.let { t ->
            Incoming.done(); onTitle(t)
            item.watch?.let { v ->
                Core.appScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                    (if (item.goOn) TitleActions.goOn(t.item.type, t.item.id, v) else TitleActions.watch(t.item.type, t.item.id, v))?.let { Core.platform.toast(it) }
                }
            }
            return@LaunchedEffect
        }
        if (clue == null || none != null) return@LaunchedEffect
        launch { delay(400); slow = true } // most are found before a dialog would be read
        when (val found = TitleFinder.find(clue)) {
            is TitleFinder.Title -> { Incoming.done(); onTitle(found); openOwn(found) }
            is TitleFinder.Words -> { Incoming.done(); onWords(found.text) }
            is TitleFinder.None -> none = found
        }
    }
    val again: () -> Unit = { none = null; attempt++ }
    OnReconnect { if (none?.passing == true) again() }
    if (ProfileGate.show) return
    if (clue?.addon != null) { AddonLinkDialog(clue.addon, onDone = Incoming::done); return }
    val n = none
    if (n != null) {
        val online by Connectivity.online.collectAsState()
        val (head, body) = StreamsNotice.noTitle(n, online)
        AlertDialog(
            onDismissRequest = Incoming::done, containerColor = Surface1,
            title = { Text(head) }, text = { Text(body, color = Muted) },
            confirmButton = {
                if (n.passing) TextButton(onClick = again) { Text("Try again", color = Accent, maxLines = 1) }
                else TextButton(onClick = { Incoming.done(); onWords("") }) { Text("Search", color = Accent, maxLines = 1) }
            },
            dismissButton = { TextButton(onClick = Incoming::done) { Text("Close", color = Muted, maxLines = 1) } },
        )
    } else if (slow) AlertDialog(
        onDismissRequest = Incoming::done, containerColor = Surface1,
        title = { Text("Finding the title…") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp), color = Accent, trackColor = Surface2)
                AskingNote()
            }
        },
        confirmButton = { TextButton(onClick = Incoming::done) { Text("Cancel", color = Muted, maxLines = 1) } },
    )
}

/** An addon's link from outside, which any web page can open: says which addon it is, and adds it if you want it. */
@Composable
private fun AddonLinkDialog(url: String, onDone: () -> Unit) {
    var attempt by remember(url) { mutableIntStateOf(0) }
    var slow by remember(url, attempt) { mutableStateOf(false) }
    var loaded by remember(url, attempt) { mutableStateOf<Result<Addon>?>(null) }
    LaunchedEffect(url, attempt) {
        val patience = launch { delay(400); slow = true }
        val r = runCatching { Core.addons.preview(url) }
        patience.cancel()
        val same = r.getOrNull()?.takeIf { a -> Core.addons.addons.value.any { it.transportUrl == a.transportUrl } }
        if (same != null) { Core.platform.toast("You already have ${same.name}"); onDone() } else loaded = r
    }
    val host = remember(url) { url.substringAfter("://").trimStart('/').takeWhile { it !in "/?#" }.substringAfterLast('@') }
    val r = loaded
    val addon = r?.getOrNull()
    when {
        addon != null -> {
            // The same one from a link with other settings takes the old one's place.
            val had = remember(addon) { Core.addons.addons.value.any { it.id == addon.id } }
            AlertDialog(
                onDismissRequest = onDone, containerColor = Surface1,
                title = { Text((if (had) "Replace " else "Add ") + addon.name.take(60) + "?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (addon.description.isNotBlank()) Text(addon.description.trim(), maxLines = 5, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull("From $host", addon.offers().ifEmpty { null }).joinToString(" · "), color = Muted, fontSize = 13.sp)
                        if (had) Text("You have this addon. This link takes its place, with the settings chosen there.", color = Muted, fontSize = 13.sp)
                    }
                },
                confirmButton = { TextButton(onClick = { onDone(); installFromLink(url) }) { Text(if (had) "Replace" else "Add", color = Accent, maxLines = 1) } },
                dismissButton = { TextButton(onClick = onDone) { Text("Cancel", color = Muted, maxLines = 1) } },
            )
        }
        r != null -> AlertDialog(
            onDismissRequest = onDone, containerColor = Surface1,
            title = { Text("Couldn't load that addon") }, text = { Text("$host didn't answer with an addon. Check your connection and the link.", color = Muted) },
            confirmButton = { TextButton(onClick = { attempt++ }) { Text("Try again", color = Accent, maxLines = 1) } },
            dismissButton = { TextButton(onClick = onDone) { Text("Close", color = Muted, maxLines = 1) } },
        )
        slow -> AlertDialog(
            onDismissRequest = onDone, containerColor = Surface1,
            title = { Text("Looking at the addon…") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp), color = Accent, trackColor = Surface2) },
            confirmButton = { TextButton(onClick = onDone) { Text("Cancel", color = Muted, maxLines = 1) } },
        )
    }
}

/** An addon's link: add it, and say how that went. */
fun installFromLink(url: String) {
    Core.appScope.launch {
        val addon = runCatching { Core.addons.install(url) }.getOrNull()
        Core.platform.toast(if (addon != null) "Added ${addon.name}" else "Couldn't install that addon")
    }
}
