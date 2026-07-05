package app.grapheneos.esim.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

// Material 3 expressive theme. On Android 12+ we always pull dynamic
// color from the system wallpaper (every device this app targets — min
// SDK 34 — has the API). The static fallbacks exist only so unit tests
// and Compose Previews running outside an Android runtime can render.

private val light_fallback = lightColorScheme()
private val dark_fallback = darkColorScheme()

@Composable
fun EsimTheme(
    use_dark_theme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val color_scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (use_dark_theme) dynamicDarkColorScheme(context)
            else dynamicLightColorScheme(context)
        }
        use_dark_theme -> dark_fallback
        else -> light_fallback
    }

    MaterialTheme(
        colorScheme = color_scheme,
        content = content,
    )
}
