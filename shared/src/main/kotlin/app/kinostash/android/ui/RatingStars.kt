package app.kinostash.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.StarHalf
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core

/** What tapping star [star] (1..5) does to [current] (out of 10): full star, then half, then unrated. */
object RatingTap {
    fun next(current: Int?, star: Int): Int? = when (current) {
        star * 2 -> star * 2 - 1
        star * 2 - 1 -> null
        else -> star * 2
    }
}

/** "Your rating" with five stars: tap a star to rate, tap it again for a half star, again to clear. */
@Composable
fun RatingStars(id: String, modifier: Modifier = Modifier, starSize: Int = 26) {
    val all by Core.ratings.all.collectAsState()
    val r = all[id]
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(if (r == null) "Rate it" else "Your rating", color = Muted, fontSize = 13.sp)
        Spacer(Modifier.width(6.dp))
        (1..5).forEach { s ->
            val icon = when {
                r == null || r < s * 2 - 1 -> Icons.Outlined.StarOutline
                r == s * 2 - 1 -> Icons.AutoMirrored.Outlined.StarHalf
                else -> Icons.Outlined.Star
            }
            Box(
                Modifier.clip(CircleShape).clickable { Core.ratings.set(id, RatingTap.next(r, s)) }.padding(5.dp),
            ) { Icon(icon, "$s stars", tint = if (r == null) Muted else Accent, modifier = Modifier.size(starSize.dp)) }
        }
        app.kinostash.android.data.Ratings.label(r)?.let { Spacer(Modifier.width(4.dp)); Text(it.removePrefix("★ "), color = Accent, fontSize = 13.sp) }
    }
}
