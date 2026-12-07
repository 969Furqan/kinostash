package app.kinostash.android.ui

import androidx.compose.runtime.Composable

/** Desktop has no system back button; screens offer their own back arrows (and Esc, see the window). */
@Composable
fun PlatformBackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    BackDispatcher.Register(enabled, onBack)
}
