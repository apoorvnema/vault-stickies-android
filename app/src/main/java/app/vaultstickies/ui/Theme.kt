package app.vaultstickies.ui

import android.os.Build
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Note colors, the same as the desktop app's `common.css`. */
data class Paper(val paper: Color, val bar: Color, val swatch: Color, val ink: Color, val faint: Color)

private val DARK_INK = Color(0xFF202124)
private val LIGHT_INK = Color(0xFFEDECE8)

val PAPERS: Map<String, Paper> = mapOf(
    "yellow" to Paper(Color(0xFFFFF6C4), Color(0xFFFFEB8A), Color(0xFFFFE66E), DARK_INK, Color(0x99202124)),
    "green" to Paper(Color(0xFFE2F7D4), Color(0xFFC4ECAC), Color(0xFFA8E08A), DARK_INK, Color(0x99202124)),
    "pink" to Paper(Color(0xFFFFE1EC), Color(0xFFFFC3D8), Color(0xFFFF9FC1), DARK_INK, Color(0x99202124)),
    "purple" to Paper(Color(0xFFECE3FF), Color(0xFFD8C7FF), Color(0xFFBFA5FF), DARK_INK, Color(0x99202124)),
    "blue" to Paper(Color(0xFFDDEFFF), Color(0xFFBDDFFF), Color(0xFF94CBFF), DARK_INK, Color(0x99202124)),
    "gray" to Paper(Color(0xFFF1F0EC), Color(0xFFDFDDD6), Color(0xFFC8C5BC), DARK_INK, Color(0x99202124)),
    "charcoal" to Paper(Color(0xFF3A3936), Color(0xFF2C2B29), Color(0xFF4A4946), LIGHT_INK, Color(0x99EDECE8)),
)

fun paperOf(color: String): Paper = PAPERS[color] ?: PAPERS.getValue("yellow")

val Highlight = Color(0xFFFFE066)

/** Keeps a dark-mode phone from recoloring this view: the app has its own light colors. */
fun View.keepOwnColors() {
    if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
}

/** Edge to edge with dark status bar icons, since the app is light even when the phone is in dark mode. */
fun ComponentActivity.setUpWindow() {
    val light = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
    enableEdgeToEdge(statusBarStyle = light, navigationBarStyle = light)
    window.decorView.keepOwnColors()
}

@Composable
fun StickiesTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Color(0xFF8A6D00),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFFFE66E),
            onPrimaryContainer = DARK_INK,
            secondaryContainer = Color(0xFFFFF0B3),
            background = Color(0xFFFBFAF6),
            surface = Color(0xFFFBFAF6),
            surfaceContainerHigh = Color(0xFFF0EEE7),
            surfaceContainerHighest = Color(0xFFEAE7DE),
            onSurface = DARK_INK,
        ),
        content = content,
    )
}
