package app.kinostash.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/** A wait shorter than this isn't worth a word. */
const val SOON_MS = 450L

/**
 * The film [waits] for data, and has for a moment: only then there's a ring in the middle of the picture. (A jump to what's here
 * already is over by then; the ring would only flash.)
 */
@Composable
fun waitsLonger(waits: Boolean): Boolean {
    var long by remember { mutableStateOf(false) }
    LaunchedEffect(waits) { if (waits) delay(SOON_MS); long = waits }
    return long && waits
}
