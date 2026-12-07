package app.kinostash.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState

/** Esc / mouse "back" button: calls the most recently registered enabled handler. */
object BackDispatcher {
    private val handlers = mutableListOf<Pair<() -> Boolean, () -> Unit>>()

    @Composable
    fun Register(enabled: Boolean, onBack: () -> Unit) {
        val e = rememberUpdatedState(enabled)
        val b = rememberUpdatedState(onBack)
        DisposableEffect(Unit) {
            val entry = Pair({ e.value }, { b.value() })
            synchronized(handlers) { handlers += entry }
            onDispose { synchronized(handlers) { handlers -= entry } }
        }
    }

    /** True if a screen handled it. */
    fun back(): Boolean {
        val h = synchronized(handlers) { handlers.lastOrNull { it.first() } } ?: return false
        h.second(); return true
    }
}
