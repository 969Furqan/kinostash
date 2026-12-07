package app.kinostash.android.ui

import androidx.compose.runtime.Composable

/** Android's back button/gesture. (The desktop app defines its own version of this function.) */
@Composable
fun PlatformBackHandler(enabled: Boolean = true, onBack: () -> Unit) = androidx.activity.compose.BackHandler(enabled, onBack)
