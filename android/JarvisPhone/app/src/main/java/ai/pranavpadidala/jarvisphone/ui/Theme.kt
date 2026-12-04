package ai.pranavpadidala.jarvisphone.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

object JarvisColors {
    val Background = Color(0xFF212121)
    val Drawer = Color(0xFF171717)
    val Surface = Color(0xFF2F2F2F)
    val SurfaceHigh = Color(0xFF3A3A3A)
    val UserBubble = Color(0xFF303030)
    val TextPrimary = Color(0xFFECECEC)
    val TextSecondary = Color(0xFFA3A3A3)
    val TextTertiary = Color(0xFF6E6E6E)
    val Border = Color(0xFF333333)
    val Accent = Color(0xFF19D8F2)
    val AccentDeep = Color(0xFF2563EB)
    val Danger = Color(0xFFF87171)
    val Success = Color(0xFF22C55E)
    val Warning = Color(0xFFF5A524)
    val CodeBackground = Color(0xFF0D0D0D)
    val CodeHeader = Color(0xFF1E1E1E)
    val InlineCode = Color(0xFF383838)

    val AvatarGradient = Brush.linearGradient(listOf(Accent, AccentDeep))
}

private val scheme = darkColorScheme(
    primary = JarvisColors.TextPrimary,
    onPrimary = Color(0xFF0D0D0D),
    secondary = JarvisColors.Accent,
    background = JarvisColors.Background,
    onBackground = JarvisColors.TextPrimary,
    surface = JarvisColors.Background,
    onSurface = JarvisColors.TextPrimary,
    surfaceVariant = JarvisColors.Surface,
    onSurfaceVariant = JarvisColors.TextSecondary,
    surfaceContainer = JarvisColors.Surface,
    surfaceContainerHigh = JarvisColors.Surface,
    surfaceContainerHighest = JarvisColors.SurfaceHigh,
    outline = JarvisColors.Border,
    error = JarvisColors.Danger
)

@Composable
fun JarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
