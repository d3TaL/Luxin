package io.github.d3tal.luxin

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.d3tal.luxin.overlay.OverlayPrefsStore
import io.github.d3tal.luxin.ui.AppControllers
import io.github.d3tal.luxin.ui.LuxinApp
import io.github.d3tal.luxin.ui.theme.LuxinTheme
import io.github.d3tal.luxin.ui.theme.resolveDarkTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        AppControllers.ensureStarted(this)

        val versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull().orEmpty().ifBlank { "0.2" }

        setContent {
            val prefs by OverlayPrefsStore.state.collectAsStateWithLifecycle()
            val darkTheme = resolveDarkTheme(prefs.appThemeMode)

            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme }
                )
                onDispose {}
            }

            LuxinTheme(darkTheme = darkTheme) {
                LuxinApp(appVersionName = versionName)
            }
        }
    }
}
