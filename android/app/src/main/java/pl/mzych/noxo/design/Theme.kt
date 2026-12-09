package pl.mzych.noxo.design

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/**
 * Theme of every Noxo app: Material 3 Expressive + Google Sans Flex. Colours come from the wallpaper
 * (Dynamic Color, always there since minSdk is 31) unless [dynamicColor] is false; then the Noxo
 * palette from [NoxoSeed] is used ("Colours: Noxo" option).
 */
@Composable
fun NoxoTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> NoxoDark
        else -> NoxoLight
    }

    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}

/** Light + dark preview pair for Noxo components (NOXO-DESIGN.md rule 5). */
@Preview(name = "Light")
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
internal annotation class NoxoPreviews

/** Wraps a preview in [NoxoTheme] on the Noxo palette (previews have no wallpaper colours) and a surface. */
@Composable
internal fun NoxoPreview(content: @Composable () -> Unit) = NoxoTheme(dynamicColor = false) {
    Surface { Box(Modifier.padding(16.dp)) { content() } }
}
