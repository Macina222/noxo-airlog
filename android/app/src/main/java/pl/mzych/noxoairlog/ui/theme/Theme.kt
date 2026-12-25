package pl.mzych.noxoairlog.ui.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// Used only when dynamic colour is off: Noxo's night violet, the same values as in Noxo DriveLog and DriveMaps
// (noxo-drive core/designsystem Theme.kt). The other roles keep Material's violet baseline, which matches it.
private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF6D4AFF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE6DEFF),
    onPrimaryContainer = Color(0xFF21005E),
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFCABEFF),
    onPrimary = Color(0xFF34009A),
    primaryContainer = Color(0xFF5531E6),
    onPrimaryContainer = Color(0xFFE6DEFF),
)

/** The app's colours, also used by the home screen widgets (outside a composition). */
fun appColorScheme(context: Context, dark: Boolean, dynamicColor: Boolean): ColorScheme = when {
    dynamicColor -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    dark -> DarkColorScheme
    else -> LightColorScheme
}

@Composable
fun NoxoAirLogTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Wallpaper colours; false shows the brand violet. Switched in Settings → General.
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    MaterialExpressiveTheme(
        colorScheme = appColorScheme(LocalContext.current, darkTheme, dynamicColor),
        typography = Typography,
        content = content
    )
}
