package app.kinostash.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.kinostash.android.Core
import app.kinostash.android.ui.FirstRun
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.UpdatePrompt
import app.kinostash.android.update.AppRelease
import app.kinostash.android.update.AppUpdates
import app.kinostash.android.update.UpdateState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** On Windows the player is in the app's own window: nothing comes up over the film by itself. */
class UpdatePromptTest {
    @get:Rule val rule = createComposeRule()
    private fun there(text: String): Boolean { rule.waitForIdle(); return rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun itWaitsForTheFilmToEnd() {
        Core.init(TestPlatform("update-prompt")); FirstRun.done()
        val found = MutableStateFlow<UpdateState>(UpdateState.Idle)
        Core.updates = object : AppUpdates {
            override val state = found
            override val lastCheck = MutableStateFlow(0L)
            override suspend fun check(quiet: Boolean): AppRelease? = null
            override suspend fun downloadAndInstall(rel: AppRelease) {}
            override suspend fun installPrepared(ready: UpdateState.ReadyToInstall) {}
            override suspend fun reinstall(installing: UpdateState.Installing) {}
            override fun reschedule() {}
        }
        var film by mutableStateOf(true)
        rule.setContent { KinostashTheme { UpdatePrompt(later = film) } }
        found.value = UpdateState.Available(AppRelease("99.0", "- Something new", "", "", null, 0, ""))
        assertEquals("over the film", false, there("99.0"))
        film = false
        assertEquals(true, there("Update available: 99.0"))
        rule.onNodeWithText("Later").performClick()
        assertEquals(false, there("99.0"))
        // Another film: not asked again after it.
        film = true; rule.waitForIdle(); film = false
        assertEquals("asked twice", false, there("99.0"))
    }
}
