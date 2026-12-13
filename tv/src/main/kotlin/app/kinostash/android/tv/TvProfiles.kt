package app.kinostash.android.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.ui.Bg
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.ProfileAvatar

/** "Who's watching?" with the remote: move to a person and press OK. */
@Composable
fun TvWhoIsWatching(onDone: () -> Unit) {
    val profiles = Core.profiles
    val current = profiles.current
    val first = remember { FocusRequester() }
    androidx.activity.compose.BackHandler(onBack = onDone)
    Box(Modifier.fillMaxSize().background(Bg).focusProperties { exit = { FocusRequester.Cancel } }.focusGroup(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Who's watching?", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(40.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                profiles.all.forEach { p ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(130.dp)) {
                        Box(
                            Modifier.then(if (p.id == current.id) Modifier.focusRequester(first) else Modifier)
                                .tvClickable(shape = CircleShape, scaleTo = 1.12f) { if (p.id == current.id) onDone() else profiles.switchTo(p.id) },
                        ) { ProfileAvatar(p, 110.dp) }
                        Spacer(Modifier.height(14.dp))
                        Text(p.name, color = Color.White, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.height(30.dp))
            Text("Each person has their own Continue watching, history, My List and Stremio account.", color = Muted, fontSize = 15.sp)
        }
    }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(60); runCatching { first.requestFocus() } }
}
