package pl.mzych.noxoairlog

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

/** The app's name as in all Noxo apps: only the second word is bold. */
@Composable
fun NoxoLogo(style: TextStyle = LocalTextStyle.current) {
    Text(buildAnnotatedString {
        append("Noxo ")
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("AirLog") }
    }, style = style)
}
