package app.kinostash.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.Surface2
import kotlinx.coroutines.launch

/** "Back to top" once a grid is a few screens down (like the phone's catalog grid). */
@Composable
fun BoxScope.BackToTop(state: LazyGridState) {
    val scope = rememberCoroutineScope()
    val far by remember(state) { derivedStateOf { state.firstVisibleItemIndex > 30 } }
    BackToTopButton(far) { scope.launch { state.animateScrollToItem(0) } }
}

/** The same for a list, e.g. Home's rows. */
@Composable
fun BoxScope.BackToTop(state: LazyListState) {
    val scope = rememberCoroutineScope()
    val far by remember(state) { derivedStateOf { state.firstVisibleItemIndex > 6 } }
    BackToTopButton(far) { scope.launch { state.animateScrollToItem(0) } }
}

@Composable
private fun BoxScope.BackToTopButton(visible: Boolean, onClick: () -> Unit) {
    AnimatedVisibility(
        visible, enter = app.kinostash.android.ui.Motion.popIn(), exit = app.kinostash.android.ui.Motion.popOut(),
        modifier = Modifier.align(Alignment.BottomEnd).padding(28.dp),
    ) {
        SmallFloatingActionButton(onClick = onClick, containerColor = Surface2, contentColor = Accent) {
            Icon(Icons.Outlined.KeyboardArrowUp, "Back to top")
        }
    }
}
