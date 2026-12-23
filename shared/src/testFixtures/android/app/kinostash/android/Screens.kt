package app.kinostash.android

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import kotlinx.coroutines.test.StandardTestDispatcher

/**
 * The screens the app itself opens, for tests in which an answer comes in while the first one is being
 * drawn. What a screen does after waiting for something happens on the main thread here, as in the real
 * app. By default the test tool goes on right where the answer came in, and what's changed on another
 * thread at that moment can get lost: now and then the app "forgot" the link it was opened with.
 */
@OptIn(ExperimentalTestApi::class)
fun appScreens(): ComposeTestRule = createEmptyComposeRule(StandardTestDispatcher())
