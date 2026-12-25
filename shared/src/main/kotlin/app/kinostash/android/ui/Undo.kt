package app.kinostash.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.Notice
import app.kinostash.android.data.Video
import app.kinostash.android.data.WatchEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The last thing you removed, which can be put back for a few seconds ("Removed X · Undo"), or something else there's a button for. */
object Undo {
    class Pending(val message: String, val button: String, val restore: () -> Unit)
    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending

    fun offer(message: String, button: String = "Undo", restore: () -> Unit) { _pending.value = Pending(message, button, restore) }

    fun undo() {
        val p = _pending.value ?: return
        _pending.value = null
        p.restore()
    }

    internal fun expire(p: Pending) { _pending.compareAndSet(p, null) }
}

/** There's nothing to play yet: you can be told once there is ([app.kinostash.android.data.WaitingList]). */
object TellMe {
    /** [words]: why there's nothing. */
    fun offer(words: String, meta: MetaDetail, video: Video?) {
        if (Core.waiting.entries.value.any { it.videoId == (video?.id ?: meta.id) }) Core.platform.toast("${words.trimEnd('.')}. You'll be told when it's there.")
        else Undo.offer(words, "Tell me when it's there") { wait(meta, video) }
    }

    /** It's there, and you're looking at the app (or the system doesn't let it say so elsewhere). */
    fun here(n: Notice) = Undo.offer(n.title + if (n.items.size > 1 || n.watch?.videoId != n.metaId) " · ${n.text}" else "", "Open") { Incoming.openTitle(n.metaType ?: return@offer, n.metaId ?: return@offer) }

    /** Says in the app what couldn't be said otherwise. For each window's root. */
    @Composable
    fun Untold() {
        val any = Core.waiting.entries.collectAsState().value.any { it.there }
        val busy = Undo.pending.collectAsState().value != null
        LaunchedEffect(any, busy) { if (any && !busy) { delay(1_500); Core.waiting.untold()?.let(::here) } }
    }

    fun wait(meta: MetaDetail, video: Video?) {
        Core.waiting.add(meta, video)
        Core.platform.askToNotify("waiting")
        Core.platform.toast("You'll get a notification once it can be watched" + if (Core.platform.looksWhileClosed) "" else ", while Kinostash is open")
    }
}

/** Taking a title off "Continue watching", with Undo. */
object ContinueUndo {
    fun dismiss(e: WatchEntry) {
        val gone = Core.history.dismissContinue(e.metaId)
        if (gone.isNotEmpty()) Undo.offer("Removed “${e.name}” from Continue watching") { Core.history.restore(gone) }
    }
}

/** Removing a title from the library, with Undo (puts back its date added and categories). */
object LibraryUndo {
    fun remove(id: String) {
        val item: LibraryItem = Core.library.items.value.find { it.id == id } ?: return
        val cats = Core.library.categoriesOf(id)
        Core.library.remove(id)
        Undo.offer("Removed “${item.name}” from your library") { Core.library.restore(item, cats) }
    }
}

/** The Undo bar: place it once per window, near the bottom. Goes away after 8 seconds. */
@Composable
fun UndoHost(modifier: Modifier = Modifier) {
    TellMe.Untold()
    val p by Undo.pending.collectAsState()
    // Keep showing the last one while it animates out.
    var shown by remember { mutableStateOf<Undo.Pending?>(null) }
    if (p != null) shown = p
    p?.let { LaunchedEffect(it) { delay(8_000); Undo.expire(it) } }
    AnimatedVisibility(p != null, modifier, enter = Motion.riseIn(), exit = Motion.riseOut()) {
        val s = shown ?: return@AnimatedVisibility
        Row(
            Modifier.widthIn(max = 560.dp).shadow(8.dp, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).background(Surface2).padding(start = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(s.message, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            TextButton(onClick = { Undo.undo() }) { Text(s.button, color = Accent, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}
