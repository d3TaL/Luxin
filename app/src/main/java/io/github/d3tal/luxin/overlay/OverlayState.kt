package io.github.d3tal.luxin.overlay

import io.github.d3tal.luxin.tracker.LiveTrackingState
import io.github.d3tal.luxin.ui.map.KongyingMapSpaces

/** High-level screen state observed by the in-game overlay. */
enum class OverlayScreenMode {
    HIDDEN,
    MINIMAP,
    BIG_MAP
}

/**
 * Confidence level of the current tracking fix, driving both marker visibility (fail-closed)
 * and the status indicator dot on the edge handle.
 */
enum class TrackingQuality {
    OFF,
    LOST,
    UNCERTAIN,
    TRACKING,
    ERROR
}

enum class HandleSide {
    LEFT,
    RIGHT
}

enum class ActiveOverlayPanel {
    NONE,
    MENU,
    FILTERS,
    SELECTION,
    CALIBRATION,
    DEV_HUD
}

/** Setting for Stage 6B marker card placement (persisted now so app/overlay share one schema). */
enum class MarkerCardPlacement {
    BOTTOM_CENTER,
    NEAR_MARKER
}

/** App (not overlay) colour theme. The in-game overlay always stays dark translucent. */
enum class AppThemeMode {
    SYSTEM,
    DARK,
    LIGHT
}

data class OverlayPreferences(
    val handleSide: HandleSide = HandleSide.RIGHT,
    val handleYFraction: Float = DEFAULT_HANDLE_Y_FRACTION,
    val showMinimapMarkers: Boolean = true,
    val showMinimapDirections: Boolean = true,
    val showQuickCollectButton: Boolean = true,
    val showBigMapMarkers: Boolean = true,
    val showCollectedDimmed: Boolean = false,
    val developerMode: Boolean = false,
    val autoLaunchGenshin: Boolean = false,
    val markerCardPlacement: MarkerCardPlacement = MarkerCardPlacement.BOTTOM_CENTER,
    val appThemeMode: AppThemeMode = AppThemeMode.SYSTEM
) {
    companion object {
        const val MIN_HANDLE_Y_FRACTION = 0.12f
        const val MAX_HANDLE_Y_FRACTION = 0.88f
        const val DEFAULT_HANDLE_Y_FRACTION = 0.42f

        fun clampHandleY(fraction: Float): Float {
            if (!fraction.isFinite()) return DEFAULT_HANDLE_Y_FRACTION
            return fraction.coerceIn(MIN_HANDLE_Y_FRACTION, MAX_HANDLE_Y_FRACTION)
        }
    }
}

/** Derived overlay state combining tracker output, user preferences, and open panels. */
data class OverlayUiState(
    val screenMode: OverlayScreenMode = OverlayScreenMode.HIDDEN,
    val quality: TrackingQuality = TrackingQuality.OFF,
    val activePanel: ActiveOverlayPanel = ActiveOverlayPanel.NONE,
    val preferences: OverlayPreferences = OverlayPreferences(),
    val statusHeadline: String = "Трекер выключен",
    val statusDetail: String? = null,
    val minimapMarkerCount: Int = 0,
    val bigMapMarkerCount: Int = 0,
    val activePresetCount: Int = 0
) {
    /** Markers on minimap are allowed only on a confirmed minimap fix with known floor. */
    val shouldShowMinimapMarkers: Boolean
        get() = screenMode == OverlayScreenMode.MINIMAP &&
            quality == TrackingQuality.TRACKING &&
            preferences.showMinimapMarkers

    /** Markers on big map are allowed only on a confirmed big-map fix with confirmed floor. */
    val shouldShowBigMapMarkers: Boolean
        get() = screenMode == OverlayScreenMode.BIG_MAP &&
            quality == TrackingQuality.TRACKING &&
            preferences.showBigMapMarkers

    /** Selection mode is available only on the big map with a confirmed position and floor. */
    val canEnterSelectionMode: Boolean
        get() = screenMode == OverlayScreenMode.BIG_MAP && quality == TrackingQuality.TRACKING
}

/**
 * Pure finite state machine mapping [LiveTrackingState] + user preferences to [OverlayUiState].
 *
 * Fail-closed safety invariant:
 * - Position without confirmed floor yields [TrackingQuality.UNCERTAIN], never [TrackingQuality.TRACKING].
 * - Unknown / pending / hidden screens yield [OverlayScreenMode.HIDDEN] so stale markers never linger.
 */
object OverlayStateMachine {

    fun isMinimapPositionConfirmed(state: LiveTrackingState): Boolean {
        if (!state.enabled || state.screenMode != "minimap") return false
        val pos = state.position ?: return false
        return (state.positionMode == "found" || state.positionMode == "track") &&
            pos.space.isNotBlank() &&
            pos.x.isFinite() && pos.y.isFinite() &&
            pos.scale.isFinite() && pos.scale > 0.0
    }

    fun isMinimapLayerConfirmed(state: LiveTrackingState): Boolean =
        isMinimapPositionConfirmed(state) &&
            state.layerMode == "known" &&
            !state.layer.isNullOrBlank()

    fun deriveScreenMode(state: LiveTrackingState): OverlayScreenMode {
        if (!state.enabled || state.status == "error") return OverlayScreenMode.HIDDEN
        return when (state.screenMode) {
            "minimap" -> OverlayScreenMode.MINIMAP
            "big_map" -> OverlayScreenMode.BIG_MAP
            else -> OverlayScreenMode.HIDDEN
        }
    }

    fun deriveQuality(state: LiveTrackingState): TrackingQuality {
        if (state.status == "error") return TrackingQuality.ERROR
        if (!state.enabled) return TrackingQuality.OFF
        return when (state.screenMode) {
            "big_map" -> when {
                state.markerLayer != null -> TrackingQuality.TRACKING
                state.bigMapGeometry != null ||
                    state.bigMapGeometryMode == "confirming" ||
                    state.bigMapGeometryMode == "moving" -> TrackingQuality.UNCERTAIN
                else -> TrackingQuality.LOST
            }
            "minimap" -> when {
                isMinimapLayerConfirmed(state) -> TrackingQuality.TRACKING
                isMinimapPositionConfirmed(state) || state.positionMode == "pending" -> TrackingQuality.UNCERTAIN
                else -> TrackingQuality.LOST
            }
            "big_map_pending" -> TrackingQuality.UNCERTAIN
            else -> TrackingQuality.LOST
        }
    }

    fun reduce(
        live: LiveTrackingState,
        preferences: OverlayPreferences,
        activePanel: ActiveOverlayPanel,
        minimapMarkerCount: Int = 0,
        bigMapMarkerCount: Int = 0
    ): OverlayUiState {
        val screenMode = deriveScreenMode(live)
        val quality = deriveQuality(live)
        val sanitizedPanel = when {
            activePanel == ActiveOverlayPanel.DEV_HUD && !preferences.developerMode -> ActiveOverlayPanel.MENU
            activePanel == ActiveOverlayPanel.SELECTION && screenMode != OverlayScreenMode.BIG_MAP -> ActiveOverlayPanel.NONE
            else -> activePanel
        }
        val (headline, detail) = formatStatus(live, screenMode, quality)
        return OverlayUiState(
            screenMode = screenMode,
            quality = quality,
            activePanel = sanitizedPanel,
            preferences = preferences,
            statusHeadline = headline,
            statusDetail = detail,
            minimapMarkerCount = minimapMarkerCount,
            bigMapMarkerCount = bigMapMarkerCount
        )
    }

    fun formatStatus(
        live: LiveTrackingState,
        screenMode: OverlayScreenMode,
        quality: TrackingQuality
    ): Pair<String, String?> {
        return when (quality) {
            TrackingQuality.OFF -> "Трекер выключен" to null
            TrackingQuality.ERROR -> "Ошибка трекера" to live.message.takeIf { it.isNotBlank() }
            TrackingQuality.TRACKING -> when (screenMode) {
                OverlayScreenMode.MINIMAP -> {
                    val space = formatSpaceName(live.position?.space)
                    val floor = formatMinimapFloorName(live.layer, live.layerName)
                    "Миникарта · $floor" to space
                }
                OverlayScreenMode.BIG_MAP -> {
                    val space = formatSpaceName(live.bigMapGeometry?.space)
                    val dec = live.bigMapLayerDecision
                    val floor = live.layerName
                        ?: if (dec?.isSurface == true) "Поверхность" else (dec?.layerId ?: "Этаж")
                    "Большая карта · $floor" to space
                }
                OverlayScreenMode.HIDDEN -> "Скрыт" to null
            }
            TrackingQuality.UNCERTAIN -> when (screenMode) {
                OverlayScreenMode.MINIMAP -> "Миникарта · этаж не подтверждён" to formatSpaceName(live.position?.space)
                OverlayScreenMode.BIG_MAP -> {
                    val sub = when (live.bigMapGeometryMode) {
                        "moving" -> "карта движется"
                        "confirming" -> "подтверждение привязки"
                        else -> "этаж не подтверждён"
                    }
                    "Большая карта · $sub" to formatSpaceName(live.bigMapGeometry?.space)
                }
                OverlayScreenMode.HIDDEN -> "Ожидание подтверждения" to live.message.takeIf { it.isNotBlank() }
            }
            TrackingQuality.LOST -> when (screenMode) {
                OverlayScreenMode.MINIMAP -> "Миникарта · поиск позиции" to null
                OverlayScreenMode.BIG_MAP -> "Большая карта · поиск" to null
                OverlayScreenMode.HIDDEN -> "Оверлей скрыт" to live.message.takeIf { it.isNotBlank() }
            }
        }
    }

    fun formatSpaceName(spaceCode: String?): String? {
        val code = spaceCode?.trim().orEmpty()
        if (code.isEmpty()) return null
        return KongyingMapSpaces.findByCode(code)?.displayName ?: code
    }

    fun formatMinimapFloorName(layerId: String?, layerName: String?): String {
        if (!layerName.isNullOrBlank()) return layerName
        if (layerId.isNullOrBlank()) return "Этаж неизвестен"
        return if (MinimapMarkerFilter.isSurfaceLayerId(layerId)) "Поверхность" else layerId
    }
}
