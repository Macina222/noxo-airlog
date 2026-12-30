package pl.mzych.noxoairlog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private val SIDE = 8.dp

/** Expressive connected button group: one option of [options] is selected, e.g. 6 h | 24 h | 3 d | 7 d. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T> SegmentedChoice(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val gap = ButtonGroupDefaults.ConnectedSpaceBetween
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge

    @Composable
    fun Option(option: T, shapes: ToggleButtonShapes, modifier: Modifier) = ToggleButton(
        checked = option == selected,
        onCheckedChange = { onSelect(option) },
        enabled = enabled,
        modifier = modifier,
        shapes = shapes,
        contentPadding = PaddingValues(SIDE, 8.dp),
    ) { Text(label(option), style = style, textAlign = TextAlign.Center) }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val longest = with(LocalDensity.current) { options.maxOf { measurer.measure(label(it), style).size.width }.toDp() }
        // Large text on a narrow phone: a word cut in two is harder to read than a longer list.
        if (longest + SIDE * 2 > (maxWidth - gap * (options.size - 1)) / options.size) {
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                options.forEach { Option(it, ButtonGroupDefaults.connectedMiddleButtonShapes(), Modifier.fillMaxWidth()) }
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            options.forEachIndexed { index, option ->
                Option(option, when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }, Modifier.weight(1f))
            }
        }
    }
}
