package io.github.hossamsanad.cardkit.demo

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// One dark scheme: the app is a protocol inspector, and hex dumps read best light on dark.
// Text colours keep a contrast ratio above 7:1 against the surfaces they sit on.
object CardKitColors {
    val Background = Color(0xFF0E1116)
    val Surface = Color(0xFF161B22)
    val Outline = Color(0xFF30363D)
    val Text = Color(0xFFE6EDF3)
    val TextMuted = Color(0xFF9DA7B3)
    val Accent = Color(0xFF5EEAD4)
    val OnAccent = Color(0xFF04201C)

    /** Bytes sent to the card. */
    val Command = Color(0xFF7DD3FC)

    /** Bytes received from the card. */
    val Response = Color(0xFFFBBF24)
    val Error = Color(0xFFFCA5A5)
}

private val Scheme = darkColorScheme(
    primary = CardKitColors.Accent,
    onPrimary = CardKitColors.OnAccent,
    background = CardKitColors.Background,
    onBackground = CardKitColors.Text,
    surface = CardKitColors.Surface,
    onSurface = CardKitColors.Text,
    surfaceVariant = CardKitColors.Surface,
    onSurfaceVariant = CardKitColors.TextMuted,
    outline = CardKitColors.Outline,
    error = CardKitColors.Error,
)

@Composable
fun CardKitTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, content = content)
}
