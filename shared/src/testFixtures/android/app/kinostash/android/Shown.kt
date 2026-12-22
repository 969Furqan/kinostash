package app.kinostash.android

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider

/** What's written on the screen, for a test that waited in vain to say. */
fun SemanticsNodeInteractionsProvider.shown(): String = runCatching {
    onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
        .flatMap { it.config[SemanticsProperties.Text] }.joinToString(" | ") { it.text }.take(800)
}.getOrElse { "? $it" }
