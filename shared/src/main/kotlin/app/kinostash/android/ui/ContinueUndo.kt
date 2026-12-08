package app.kinostash.android.ui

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.WatchEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Removing a title from "Continue watching" can be undone for a few seconds. */
object ContinueUndo {
    class Pending(val name: String, val entries: List<WatchEntry>)
    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending

    fun dismiss(e: WatchEntry) {
        val gone = Core.history.dismissContinue(e.metaId)
        _pending.value = if (gone.isEmpty()) null else Pending(e.name, gone)
    }

    fun undo() {
        val p = _pending.value ?: return
        _pending.value = null
        Core.history.restore(p.entries)
    }

    internal fun expire(p: Pending) { _pending.compareAndSet(p, null) }
}

/** "Removed X · Undo", shown where the Continue watching row is; goes away after 8 seconds. */
@Composable
fun ContinueUndoBar(modifier: Modifier = Modifier) {
    val p by ContinueUndo.pending.collectAsState()
    val pending = p ?: return
    LaunchedEffect(pending) { delay(8_000); ContinueUndo.expire(pending) }
    Row(
        modifier.widthIn(max = 560.dp).clip(RoundedCornerShape(10.dp)).background(Surface2).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Removed “${pending.name}” from Continue watching", fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { ContinueUndo.undo() }) { Text("Undo", color = Accent, fontWeight = FontWeight.Bold) }
    }
}
