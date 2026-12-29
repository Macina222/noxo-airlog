package pl.mzych.noxoairlog

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.ShowChart
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The tabs of the app: label + icon.
enum class AppTab(val label: String, val icon: ImageVector) {
    NOW("Now", Icons.Rounded.Air),
    OUTSIDE("Outside", Icons.Rounded.Cloud),   // icon replaced by the current weather once the forecast loads
    STATE("State", Icons.Rounded.Tune),
    CHARTS("Charts", Icons.Rounded.ShowChart),
    REPORTS("Reports", Icons.Rounded.Assessment),
}

/** Empty space at the end of each tab's scrolling column: room for the floating pill + system bar. */
@Composable
fun BottomBarSpacer() {
    Spacer(Modifier.navigationBarsPadding().height(84.dp))
}

// Floating pill-shaped bar: the active tab is a filled pill with icon + label,
// the others show only their icon. Size and colour changes are animated.
@Composable
fun PillNavBar(
    selected: AppTab,
    onSelect: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
    iconFor: (AppTab) -> ImageVector = { it.icon },
    alertOn: (AppTab) -> Boolean = { false },   // red "!" badge on the tab's icon
) {
    // Large text would push the last tab off the bar, and on a small phone the usual paddings alone take all the room.
    val density = LocalDensity.current
    val itemPadding = if (LocalConfiguration.current.screenWidthDp < 400) 12.dp else 18.dp
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.2f))) {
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
            AppTab.entries.forEach { tab ->
                PillNavItem(tab = tab, icon = iconFor(tab), selected = tab == selected, alert = alertOn(tab), padding = itemPadding, onClick = { onSelect(tab) })
            }
        }
    }
    }
}

@Composable
private fun PillNavItem(tab: AppTab, icon: ImageVector, selected: Boolean, alert: Boolean, padding: Dp, onClick: () -> Unit) {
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
            .semantics { contentDescription = tab.label }
            .clip(CircleShape)
            .background(background)
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .animateContentSize(motion.fastSpatialSpec())
            .padding(horizontal = padding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Cross-fades when the icon changes (e.g. the Outside tab's weather).
        BadgedBox(badge = { if (alert) Badge { Text("!") } }) {
            Crossfade(targetState = icon, animationSpec = motion.defaultEffectsSpec(), label = "tab icon") {
                Icon(imageVector = it, contentDescription = if (alert) "needs attention" else null, tint = content)
            }
        }
        AnimatedVisibility(
            visible = selected,
            enter = fadeIn(motion.defaultEffectsSpec()) + expandHorizontally(motion.fastSpatialSpec()),
            exit = fadeOut(motion.fastEffectsSpec()) + shrinkHorizontally(motion.fastSpatialSpec()),
        ) {
            Text(
                text = tab.label,
                color = content,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}
