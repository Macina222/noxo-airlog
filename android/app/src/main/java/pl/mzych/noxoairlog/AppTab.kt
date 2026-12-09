package pl.mzych.noxoairlog

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ShowChart
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.graphics.vector.ImageVector

// The tabs of the app: label + icon.
enum class AppTab(val label: String, val icon: ImageVector) {
    NOW("Now", Icons.Rounded.Air),
    OUTSIDE("Outside", Icons.Rounded.Cloud),   // icon replaced by the current weather once the forecast loads
    STATE("State", Icons.Rounded.Tune),
    CHARTS("Charts", Icons.Rounded.ShowChart),
    REPORTS("Reports", Icons.Rounded.Assessment),
}
