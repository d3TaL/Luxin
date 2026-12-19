package io.github.d3tal.luxin.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

/**
 * Shared Intent protocol for external Luxin add-on modules (installed & updated independently,
 * hidden from the launcher drawer, executed inside Luxin's task via `startActivityForResult`).
 */
object AppsampleModuleContract {
    const val ACTION_IMPORT_APPSAMPLE = "io.github.d3tal.luxin.module.ACTION_IMPORT_APPSAMPLE"
    const val LEGACY_ACTION_EXPORT = "com.appsample.export.ACTION_EXPORT"

    const val META_MODULE_ID = "luxin.module.id"
    const val META_PROTOCOL_VERSION = "luxin.module.protocol_version"

    const val PROTOCOL_VERSION = 1

    const val EXTRA_PROTOCOL_VERSION = "luxin.extra.PROTOCOL_VERSION"
    const val EXTRA_DARK_THEME = "luxin.extra.DARK_THEME"
    const val EXTRA_IMPORT_MODE = "luxin.extra.IMPORT_MODE"
    const val EXTRA_MARKER_COUNT = "luxin.extra.MARKER_COUNT"
    const val EXTRA_LABEL_COUNT = "luxin.extra.LABEL_COUNT"
    const val EXTRA_SOURCE_FORMAT = "luxin.extra.SOURCE_FORMAT"
}

/**
 * Shared Intent protocol between Luxin and the external Wish URL exporter module
 * (`io.github.d3tal.luxin.module.wish`). Mirrors `LuxinWishContract`.
 */
object WishModuleContract {
    const val ACTION_FETCH_WISH_URL = "io.github.d3tal.luxin.module.ACTION_FETCH_WISH_URL"

    const val META_MODULE_ID = "luxin.module.id"
    const val META_PROTOCOL_VERSION = "luxin.module.protocol_version"
    const val MODULE_ID = "wish_url"
    const val PROTOCOL_VERSION = 1

    const val EXTRA_PROTOCOL_VERSION = "luxin.extra.PROTOCOL_VERSION"
    const val EXTRA_DARK_THEME = "luxin.extra.DARK_THEME"

    const val EXTRA_WISH_URL = "luxin.extra.WISH_URL"
    const val EXTRA_AUTHKEY = "luxin.extra.AUTHKEY"
    const val EXTRA_AUTHKEY_VER = "luxin.extra.AUTHKEY_VER"
    const val EXTRA_SIGN_TYPE = "luxin.extra.SIGN_TYPE"
    const val EXTRA_GAME_BIZ = "luxin.extra.GAME_BIZ"
    const val EXTRA_REGION = "luxin.extra.REGION"
    const val EXTRA_LANG = "luxin.extra.LANG"
    const val EXTRA_API_ENDPOINT = "luxin.extra.API_ENDPOINT"
    const val EXTRA_SOURCE_METHOD = "luxin.extra.SOURCE_METHOD"
    const val EXTRA_CAPTURED_AT_MS = "luxin.extra.CAPTURED_AT_MS"
}

data class WishModuleResult(
    val wishUrl: String,
    val apiEndpoint: String? = null,
    val region: String? = null,
    val gameBiz: String? = null,
    val sourceMethod: String? = null,
    val capturedAtMs: Long = 0L
)

data class LuxinModuleInfo(
    val packageName: String,
    val activityName: String,
    val action: String,
    val versionName: String,
    val versionCode: Long,
    val protocolVersion: Int
) {
    /** True when the installed module speaks the direct-result Luxin protocol (v1+). */
    val supportsDirectImport: Boolean
        get() = protocolVersion >= AppsampleModuleContract.PROTOCOL_VERSION ||
            action == AppsampleModuleContract.ACTION_IMPORT_APPSAMPLE ||
            action == WishModuleContract.ACTION_FETCH_WISH_URL
}

object LuxinModuleBridge {

    fun detectAppsampleModule(context: Context): LuxinModuleInfo? {
        val pm = context.packageManager
        return resolveForAction(pm, AppsampleModuleContract.ACTION_IMPORT_APPSAMPLE)
            ?: resolveForAction(pm, AppsampleModuleContract.LEGACY_ACTION_EXPORT)
    }

    fun detectWishModule(context: Context): LuxinModuleInfo? {
        val pm = context.packageManager
        return resolveForAction(pm, WishModuleContract.ACTION_FETCH_WISH_URL)
    }

    private fun resolveForAction(pm: PackageManager, action: String): LuxinModuleInfo? {
        val intent = Intent(action).addCategory(Intent.CATEGORY_DEFAULT)
        val matches = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, PackageManager.GET_META_DATA)
        }
        val info = matches.firstOrNull()?.activityInfo ?: return null
        val pkgName = info.packageName
        val pkgInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkgName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkgName, 0)
            }
        }.getOrNull()
        val versionName = pkgInfo?.versionName?.takeIf { it.isNotBlank() } ?: "?"
        val versionCode = pkgInfo?.longVersionCode ?: 0L
        val protocol = info.metaData?.getInt(AppsampleModuleContract.META_PROTOCOL_VERSION, 0) ?: 0
        return LuxinModuleInfo(
            packageName = pkgName,
            activityName = info.name,
            action = action,
            versionName = versionName,
            versionCode = versionCode,
            protocolVersion = protocol
        )
    }

    /**
     * Builds an explicit in-task Intent (no `FLAG_ACTIVITY_NEW_TASK`) so the module Activity runs
     * as part of Luxin's task and returns the exported JSON FileProvider URI via `setResult`.
     */
    fun createAppsampleImportIntent(
        module: LuxinModuleInfo,
        darkTheme: Boolean,
        importMode: ImportMode
    ): Intent = Intent(module.action).apply {
        component = ComponentName(module.packageName, module.activityName)
        putExtra(AppsampleModuleContract.EXTRA_PROTOCOL_VERSION, AppsampleModuleContract.PROTOCOL_VERSION)
        putExtra(AppsampleModuleContract.EXTRA_DARK_THEME, darkTheme)
        putExtra(AppsampleModuleContract.EXTRA_IMPORT_MODE, importMode.name)
    }

    fun createWishFetchIntent(
        module: LuxinModuleInfo,
        darkTheme: Boolean
    ): Intent = Intent(module.action).apply {
        component = ComponentName(module.packageName, module.activityName)
        putExtra(WishModuleContract.EXTRA_PROTOCOL_VERSION, WishModuleContract.PROTOCOL_VERSION)
        putExtra(WishModuleContract.EXTRA_DARK_THEME, darkTheme)
    }

    fun extractWishResult(resultData: Intent?): WishModuleResult? {
        if (resultData == null) return null
        val url = resultData.getStringExtra(WishModuleContract.EXTRA_WISH_URL)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        return WishModuleResult(
            wishUrl = url,
            apiEndpoint = resultData.getStringExtra(WishModuleContract.EXTRA_API_ENDPOINT)?.takeIf { it.isNotBlank() },
            region = resultData.getStringExtra(WishModuleContract.EXTRA_REGION)?.takeIf { it.isNotBlank() },
            gameBiz = resultData.getStringExtra(WishModuleContract.EXTRA_GAME_BIZ)?.takeIf { it.isNotBlank() },
            sourceMethod = resultData.getStringExtra(WishModuleContract.EXTRA_SOURCE_METHOD)?.takeIf { it.isNotBlank() },
            capturedAtMs = resultData.getLongExtra(WishModuleContract.EXTRA_CAPTURED_AT_MS, 0L)
        )
    }

    fun extractResultUri(resultData: Intent?): Uri? {
        if (resultData == null) return null
        resultData.data?.let { return it }
        val clip = resultData.clipData
        if (clip != null && clip.itemCount > 0) {
            return clip.getItemAt(0)?.uri
        }
        return null
    }
}
