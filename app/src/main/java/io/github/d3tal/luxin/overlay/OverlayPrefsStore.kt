package io.github.d3tal.luxin.overlay

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight persistent store for overlay UI preferences.
 * Shared between [OverlayService] and the main app screens via [state].
 */
object OverlayPrefsStore {
    private const val PREFS_NAME = "luxin_overlay_prefs"
    private const val KEY_HANDLE_SIDE = "handle_side"
    private const val KEY_HANDLE_Y = "handle_y_fraction"
    private const val KEY_SHOW_MINIMAP = "show_minimap_markers"
    private const val KEY_SHOW_MINIMAP_DIRECTIONS = "show_minimap_directions"
    private const val KEY_SHOW_QUICK_COLLECT = "show_quick_collect_button"
    private const val KEY_SHOW_BIGMAP = "show_bigmap_markers"
    private const val KEY_SHOW_COLLECTED = "show_collected_dimmed"
    private const val KEY_DEV_MODE = "developer_mode"
    private const val KEY_AUTO_LAUNCH = "auto_launch_genshin"
    private const val KEY_CARD_PLACEMENT = "marker_card_placement"
    private const val KEY_APP_THEME = "app_theme_mode"

    private val _state = MutableStateFlow(OverlayPreferences())
    val state: StateFlow<OverlayPreferences> = _state.asStateFlow()

    @Volatile
    private var loaded = false

    fun load(context: Context): OverlayPreferences {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val side = runCatching {
            HandleSide.valueOf(prefs.getString(KEY_HANDLE_SIDE, HandleSide.RIGHT.name) ?: HandleSide.RIGHT.name)
        }.getOrDefault(HandleSide.RIGHT)
        val yFraction = OverlayPreferences.clampHandleY(
            prefs.getFloat(KEY_HANDLE_Y, OverlayPreferences.DEFAULT_HANDLE_Y_FRACTION)
        )
        val placement = runCatching {
            MarkerCardPlacement.valueOf(
                prefs.getString(KEY_CARD_PLACEMENT, MarkerCardPlacement.BOTTOM_CENTER.name)
                    ?: MarkerCardPlacement.BOTTOM_CENTER.name
            )
        }.getOrDefault(MarkerCardPlacement.BOTTOM_CENTER)
        val themeMode = runCatching {
            AppThemeMode.valueOf(prefs.getString(KEY_APP_THEME, AppThemeMode.SYSTEM.name) ?: AppThemeMode.SYSTEM.name)
        }.getOrDefault(AppThemeMode.SYSTEM)
        val loadedPrefs = OverlayPreferences(
            handleSide = side,
            handleYFraction = yFraction,
            showMinimapMarkers = prefs.getBoolean(KEY_SHOW_MINIMAP, true),
            showMinimapDirections = prefs.getBoolean(KEY_SHOW_MINIMAP_DIRECTIONS, true),
            showQuickCollectButton = prefs.getBoolean(KEY_SHOW_QUICK_COLLECT, true),
            showBigMapMarkers = prefs.getBoolean(KEY_SHOW_BIGMAP, true),
            showCollectedDimmed = prefs.getBoolean(KEY_SHOW_COLLECTED, false),
            developerMode = prefs.getBoolean(KEY_DEV_MODE, false),
            autoLaunchGenshin = prefs.getBoolean(KEY_AUTO_LAUNCH, false),
            markerCardPlacement = placement,
            appThemeMode = themeMode
        )
        loaded = true
        _state.value = loadedPrefs
        return loadedPrefs
    }

    fun ensureLoaded(context: Context): OverlayPreferences =
        if (loaded) _state.value else load(context)

    fun update(context: Context, transform: (OverlayPreferences) -> OverlayPreferences): OverlayPreferences {
        val current = ensureLoaded(context)
        val updatedRaw = transform(current)
        val updated = updatedRaw.copy(
            handleYFraction = OverlayPreferences.clampHandleY(updatedRaw.handleYFraction)
        )
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_HANDLE_SIDE, updated.handleSide.name)
            .putFloat(KEY_HANDLE_Y, updated.handleYFraction)
            .putBoolean(KEY_SHOW_MINIMAP, updated.showMinimapMarkers)
            .putBoolean(KEY_SHOW_MINIMAP_DIRECTIONS, updated.showMinimapDirections)
            .putBoolean(KEY_SHOW_QUICK_COLLECT, updated.showQuickCollectButton)
            .putBoolean(KEY_SHOW_BIGMAP, updated.showBigMapMarkers)
            .putBoolean(KEY_SHOW_COLLECTED, updated.showCollectedDimmed)
            .putBoolean(KEY_DEV_MODE, updated.developerMode)
            .putBoolean(KEY_AUTO_LAUNCH, updated.autoLaunchGenshin)
            .putString(KEY_CARD_PLACEMENT, updated.markerCardPlacement.name)
            .putString(KEY_APP_THEME, updated.appThemeMode.name)
            .apply()
        _state.value = updated
        return updated
    }
}
