package app.kinostash.android.ui

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType

// Filling in a form without going for its button: with Enter on a computer, with ✓ on a phone's or a TV's own keyboard.
// (On a TV that keyboard is in front of the button, and has to be closed first.)

/** A field with more of them below: on to the next. */
fun nextField(type: KeyboardType = KeyboardType.Text) = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Next)

/** The last field: the form is sent ([submit]). */
fun lastField(type: KeyboardType = KeyboardType.Text) = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Done)

/** Does what the form's button does, [ready] or not as that is. */
fun submit(ready: Boolean, go: () -> Unit) = KeyboardActions { defaultKeyboardAction(ImeAction.Done); if (ready) go() }
