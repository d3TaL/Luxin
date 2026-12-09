package io.github.d3tal.luxin.overlay

import android.content.Context
import android.content.Intent

/**
 * Helper to detect and launch Genshin Impact (Global / CN / Bilibili packages).
 * Package visibility is declared via <queries> in AndroidManifest.xml.
 */
object GenshinLauncher {

    val KNOWN_PACKAGES = listOf(
        "com.miHoYo.GenshinImpact",
        "com.miHoYo.Yuanshen",
        "com.miHoYo.GenshinImpact.bilibili"
    )

    fun findLaunchIntent(context: Context): Intent? {
        val pm = context.packageManager
        for (pkg in KNOWN_PACKAGES) {
            val intent = pm.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return intent
            }
        }
        return null
    }

    fun isInstalled(context: Context): Boolean = findLaunchIntent(context) != null

    /** Returns true if Genshin Impact was launched successfully. */
    fun launch(context: Context): Boolean {
        val intent = findLaunchIntent(context) ?: return false
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
