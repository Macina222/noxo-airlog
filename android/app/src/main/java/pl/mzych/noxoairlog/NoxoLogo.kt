package pl.mzych.noxoairlog

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import pl.mzych.noxoairlog.data.AppSettings

/** The app's name as in all Noxo apps: only the second word is bold. */
@Composable
fun NoxoLogo(style: TextStyle = LocalTextStyle.current) {
    Text(buildAnnotatedString {
        append("Noxo ")
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("AirLog") }
    }, style = style)
}

/** The app's icon in a circle: wallpaper colours, or without them the launcher icon's own. */
@Composable
fun NoxoBadge(size: Dp, iconSize: Dp) {
    val scheme = MaterialTheme.colorScheme
    val dynamic = AppSettings.dynamicColor
    Box(
        Modifier.size(size).background(if (dynamic) scheme.primaryContainer else Color(0xFF6D4AFF), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.Air, contentDescription = null, tint = if (dynamic) scheme.onPrimaryContainer else Color.White,
            modifier = Modifier.size(iconSize))
    }
}
