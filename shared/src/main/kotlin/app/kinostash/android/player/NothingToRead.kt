package app.kinostash.android.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.SoundWish
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.Motion
import kotlinx.coroutines.delay

/**
 * What plays is in a language you don't speak, and there are no subtitles you can read: none in the film, and none from an addon
 * (for a donghua there mostly aren't any). A copy's name often doesn't say what it has; that turns out once it's open. Then one
 * that does say so is offered instead.
 */
class NothingToRead {
    /** A copy that has some. For the one that plays: [clear] it for the next. */
    val offer = mutableStateOf<StreamItem?>(null)
    /** What you read them in: "English". */
    var language = ""
        private set
    /** The copies that turned out to have none. */
    private val without = HashSet<String>()

    fun clear() { offer.value = null }

    /** Nothing in your language is there for [req]. [tracks]: what the film's own subtitles are in, null for one that doesn't say. [heard]: what its sound is in, as far as it says. */
    suspend fun look(req: PlayRequest, tracks: List<String?>, heard: String?) {
        val on = req.source ?: return
        val copies = Core.addons.streams(req.metaType, req.videoId)
        val wish = Sound.wish(req.metaType, req.metaId, copies)
        val wanted = wish.reads ?: return
        if (knownLanguage(heard) == wanted || tracks.any { it == null || knownLanguage(it) == wanted }) return
        // (It says it has them, and there's nothing in the file: they're in the picture.)
        if (tracks.isEmpty() && wish.reading(on) == SoundWish.YES) return
        without += on.key
        language = languageDisplayName(wanted)
        val others = copies.filter { it.isPlayable && it.other == null && it.key !in without && wish.reading(it) == SoundWish.YES }
        offer.value = StreamPicker.pick(others, TrackMemory.quality(req.metaId), sound = wish, room = MobileData.room(req.metaType, req.metaId))?.takeIf { !it.isTorrent || (it.seeders ?: FEWEST) >= FEWEST }
    }

    companion object {
        /** With fewer who share it, it may never come. */
        private const val FEWEST = 2

        /** Subtitles in the film that don't say what they're in: they may well be yours, unless this copy was made for others. */
        fun mayBeYours(req: PlayRequest): Boolean = req.source?.let { Sound.wish(req.metaType, req.metaId, listOf(it)).reading(it) != SoundWish.NO } ?: true
    }
}

/** The offer, for a while. (As a question: subtitles can be in the picture, too, where only you see them.) */
@Composable
fun NothingToReadLine(n: NothingToRead, modifier: Modifier = Modifier, onTake: (StreamItem) -> Unit) {
    val offer = n.offer.value
    var gone by remember(offer?.key) { mutableStateOf(false) }
    LaunchedEffect(offer?.key) { if (offer != null) { delay(20_000); gone = true } }
    AnimatedVisibility(offer != null && !gone, modifier, enter = Motion.riseIn(), exit = Motion.riseOut()) {
        // (Still there while it goes away.)
        var last by remember { mutableStateOf(offer) }
        if (offer != null) last = offer
        Row(Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xE61C1E24)).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("No ${n.language} subtitles? Another copy has them.", color = Color.White, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            TextButton(onClick = { gone = true; last?.let(onTake) }) { Text("Take that one", color = Accent, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            IconButton(onClick = { gone = true }) { Icon(Icons.Outlined.Close, "Not now", tint = Color(0xFFB9BDC6), modifier = Modifier.size(18.dp)) }
        }
    }
}
