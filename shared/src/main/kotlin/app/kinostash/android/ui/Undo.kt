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
import app.kinostash.android.data.WatchEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The last thing you removed, which can be put back for a few seconds ("Removed X · Undo"). */
object Undo {
    class Pending(val message: String, val restore: () -> Unit)
    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending

    fun offer(message: String, restore: () -> Unit) { _pending.value = Pending(message, restore) }

    fun undo() {
        val p = _pending.value ?: return
        _pending.value = null
        p.restore()
    }

    internal fun expire(p: Pending) { _pending.compareAndSet(p, null) }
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
    val p by Undo.pending.collectAsState()
    // Keep showing the last one while it animates out.
    var shown by remember { mutableStateOf<Undo.Pending?>(null) }
    if (p != null) shown = p
    p?.let { LaunchedEffect(it) { delay(8_000); Undo.expire(it) } }
    AnimatedVisibility(p != null, modifier, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
        val s = shown ?: return@AnimatedVisibility
        Row(
            Modifier.widthIn(max = 560.dp).shadow(8.dp, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).background(Surface2).padding(start = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(s.message, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            TextButton(onClick = { Undo.undo() }) { Text("Undo", color = Accent, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}
