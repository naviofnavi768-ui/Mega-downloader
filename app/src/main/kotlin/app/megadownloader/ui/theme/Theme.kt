package app.megadownloader.ui.theme

import android.graphics.Color
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import app.megadownloader.core.settings.ThemeMode

val supportsDynamicColor: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

@Composable
fun AppTheme(mode: ThemeMode = ThemeMode.SYSTEM, dynamicColor: Boolean = false, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val colors = when {
        dynamicColor && supportsDynamicColor -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colors, content = content)
}

/** 상태 표시줄의 글자와 아래쪽 단추를 앱에서 고른 밝기에 맞춘다. 시스템의 밝기와 다를 수 있다. */
@Composable
fun MatchSystemBars() {
    val activity = LocalActivity.current as? ComponentActivity
    val surface = MaterialTheme.colorScheme.surface
    DisposableEffect(activity, surface) {
        val dark = surface.luminance() < 0.5f
        // 목록이 아래쪽 단추 뒤로 지나갈 때 글자가 겹쳐 보이지 않게 한다. Android 10부터는 이 색을 쓰지 않고 시스템이 가려 준다.
        val scrim = surface.copy(alpha = 0.9f).toArgb()
        activity?.enableEdgeToEdge(
            SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
            SystemBarStyle.auto(scrim, scrim) { dark },
        )
        onDispose {}
    }
}
