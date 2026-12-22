package app.kinostash.android.ui

import androidx.compose.runtime.snapshots.Snapshot

/**
 * Screen state that belongs to the whole app (kept in an object, not in a screen):
 * `var open by appState { mutableStateOf(false) }`.
 *
 * An object comes to life with whoever touches it first. If that's a background thread while a screen is
 * being drawn, state made the plain way is newer than what that screen may see: reading it throws
 * ("Reading a state that was created after the snapshot was taken") and the app closes. Made in here, every
 * screen can read it, whenever it was started.
 */
inline fun <T> appState(crossinline make: () -> T): T = if (Snapshot.isInSnapshot) make() else Snapshot.withMutableSnapshot { make() }
