package pl.mzych.noxo.design

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** Empty space at the end of each screen's scrolling column: room for the floating pill + system bar. */
@Composable
fun BottomBarSpacer() {
    Spacer(Modifier.navigationBarsPadding().height(84.dp))
}

/**
 * Floating pill-shaped bottom navigation: the active item is a filled pill with icon + label,
 * the others show only their icon. Size and colour changes are animated.
 * Use with [BottomBarSpacer] at the end of each scrolling screen.
 * [alert] returns the accessibility text for a red "!" badge on the item, or null for no badge.
 */
@Composable
fun <T> PillNavBar(
    items: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    icon: (T) -> ImageVector,
    modifier: Modifier = Modifier,
    alert: (T) -> String? = { null },
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { item ->
                PillNavItem(label = label(item), icon = icon(item), selected = item == selected, alert = alert(item), onClick = { onSelect(item) })
            }
        }
    }
}

@Composable
private fun PillNavItem(label: String, icon: ImageVector, selected: Boolean, alert: String?, onClick: () -> Unit) {
    val motion = MaterialTheme.motionScheme
    val background by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
        animationSpec = motion.defaultEffectsSpec(),
        label = "pill background",
    )
    val content by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = motion.defaultEffectsSpec(),
        label = "pill content",
    )
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(background)
            .clickable(onClick = onClick)
            .animateContentSize(motion.fastSpatialSpec())
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Cross-fades when the icon changes (e.g. a live weather icon).
        BadgedBox(badge = { if (alert != null) Badge { Text("!") } }) {
            Crossfade(targetState = icon, animationSpec = motion.defaultEffectsSpec(), label = "item icon") {
                Icon(imageVector = it, contentDescription = alert ?: label, tint = content)
            }
        }
        AnimatedVisibility(
            visible = selected,
            enter = fadeIn(motion.defaultEffectsSpec()) + expandHorizontally(motion.fastSpatialSpec()),
            exit = fadeOut(motion.fastEffectsSpec()) + shrinkHorizontally(motion.fastSpatialSpec()),
        ) {
            Text(
                text = label,
                color = content,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

@NoxoPreviews
@Composable
private fun PillNavBarPreview() = NoxoPreview {
    val icons = mapOf("Home" to Icons.Rounded.Home, "Info" to Icons.Rounded.Info, "Settings" to Icons.Rounded.Settings)
    PillNavBar(
        items = icons.keys.toList(),
        selected = "Home",
        onSelect = {},
        label = { it },
        icon = { icons.getValue(it) },
        alert = { if (it == "Info") "Info, needs attention" else null },
    )
}
