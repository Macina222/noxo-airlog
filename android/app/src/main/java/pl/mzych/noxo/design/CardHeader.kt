package pl.mzych.noxo.design

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.rounded.Info
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Card title used across the app: icon in the theme colour + bold title, so it stands out from the
 * card's content (testers said plain grey titles blended in).
 */
@Composable
fun CardHeader(icon: ImageVector, title: String, modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 8.dp))
    }
}

/** Big bold title at the top of each screen ("Right now", "Reports", …). One per screen. */
@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, modifier = modifier)
}

/** Small heading above a group of cards inside a screen; lighter than [CardHeader]. */
@Composable
fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 10.dp, start = 4.dp))
}

/** One explanation row: small icon + text. Use for lists of facts or hints inside an expanded card. */
@Composable
fun DetailRow(icon: ImageVector, text: String, tint: Color = MaterialTheme.colorScheme.primary) {
    Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(top = 8.dp)) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.padding(top = 2.dp).size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 10.dp))
    }
}

/** Small ▾ that turns over when a card or list is expanded. [contentDescription] says what a tap does. */
@Composable
fun ExpandIndicator(expanded: Boolean, contentDescription: String?, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val turn by animateFloatAsState(if (expanded) 180f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "arrow")
    Icon(Icons.Rounded.ExpandMore, contentDescription = contentDescription, tint = tint,
        modifier = Modifier.padding(start = 4.dp).size(20.dp).rotate(turn))
}

@NoxoPreviews
@Composable
private fun HeadersPreview() = NoxoPreview {
    Column {
        ScreenTitle("Screen title")
        SectionTitle("Section title")
        CardHeader(Icons.Rounded.Info, "Card title", Modifier.padding(top = 12.dp))
        DetailRow(Icons.Rounded.Info, "One explanation row with an icon")
        Row(Modifier.padding(top = 8.dp)) {
            ExpandIndicator(expanded = false, contentDescription = null)
            ExpandIndicator(expanded = true, contentDescription = null)
        }
    }
}
