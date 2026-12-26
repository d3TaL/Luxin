package io.github.d3tal.luxin.overlay

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.d3tal.luxin.capture.CaptureResult
import io.github.d3tal.luxin.data.FilterPresetSummary
import io.github.d3tal.luxin.data.MapIconRepository
import io.github.d3tal.luxin.data.OverlayDataSnapshot
import io.github.d3tal.luxin.data.filters.BroadFilterIndex
import io.github.d3tal.luxin.tracker.BigMapMarkerWithLayer
import io.github.d3tal.luxin.tracker.LiveTrackingState
import io.github.d3tal.luxin.tracker.formatTrackingHud
import io.github.d3tal.luxin.ui.theme.LuxinOverlayColors
import io.github.d3tal.luxin.ui.theme.LuxinOverlayTypography

data class OverlayPanelCallbacks(
    val onDismiss: () -> Unit,
    val onNavigatePanel: (ActiveOverlayPanel) -> Unit,
    val onToggleTracker: () -> Unit,
    val onToggleMinimapLayer: () -> Unit,
    val onToggleMinimapDirections: () -> Unit,
    val onToggleQuickCollect: () -> Unit,
    val onToggleBigMapLayer: () -> Unit,
    val onToggleShowCollected: () -> Unit,
    val onToggleBroadFilter: (String) -> Unit,
    val onClearAllFilters: () -> Unit,
    val onTogglePreset: (Long) -> Unit,
    val onDisableAllPresets: () -> Unit,
    val onSelectMarker: (PickedBigMapMarker?) -> Unit,
    val onToggleMarkerCollected: (markerId: Long, collected: Boolean) -> Unit,
    val onHideMarker: (markerId: Long) -> Unit,
    val onToggleDeveloperMode: (Boolean) -> Unit,
    val onOpenApp: () -> Unit,
    val onStopAll: () -> Unit,
    // Calibration
    val onCalibrationAdjust: (dxSign: Float, dySign: Float, drSign: Float) -> Unit,
    val onCalibrationCycleStep: () -> Unit,
    val onCalibrationReset: () -> Unit,
    // Developer HUD
    val onToggleTrackingPoints: () -> Unit,
    val onTogglePrediction: () -> Unit,
    val onToggleTestGrid: () -> Unit,
    val onResetTestPin: () -> Unit,
    val onToggleLeakTestRing: () -> Unit,
    val onTakeSnapshot: (hideOverlay: Boolean) -> Unit
)

data class DevHudSnapshot(
    val showTrackingPoints: Boolean = false,
    val predictionEnabled: Boolean = false,
    val showTestGrid: Boolean = false,
    val showLeakTestRing: Boolean = false,
    val latestCapture: CaptureResult? = null
)

@Composable
fun OverlayPanelHost(
    uiState: OverlayUiState,
    liveState: LiveTrackingState,
    dataSnapshot: OverlayDataSnapshot,
    visibleBigMapMarkers: List<BigMapMarkerWithLayer>,
    selectedMarker: PickedBigMapMarker?,
    captureRunning: Boolean,
    calibration: RingCalibration,
    shortSidePx: Int,
    calibrationStepPx: Int,
    devHud: DevHudSnapshot,
    callbacks: OverlayPanelCallbacks
) {
    if (uiState.activePanel == ActiveOverlayPanel.SELECTION) {
        OverlaySelectionHost(
            placement = uiState.preferences.markerCardPlacement,
            visibleMarkers = visibleBigMapMarkers,
            geometry = liveState.bigMapGeometry,
            dataSnapshot = dataSnapshot,
            selectedMarker = selectedMarker,
            onSelectMarker = callbacks.onSelectMarker,
            onToggleCollected = callbacks.onToggleMarkerCollected,
            onHideMarker = callbacks.onHideMarker,
            onExitSelection = callbacks.onDismiss
        )
        return
    }
    val panelAlignment = when {
        uiState.activePanel == ActiveOverlayPanel.CALIBRATION -> Alignment.CenterEnd
        uiState.preferences.handleSide == HandleSide.LEFT -> Alignment.CenterStart
        else -> Alignment.CenterEnd
    }
    val scrimColor = if (uiState.activePanel == ActiveOverlayPanel.CALIBRATION) {
        Color.Transparent
    } else {
        Color(0x2E000000)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scrimColor)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = callbacks.onDismiss
            )
            .padding(horizontal = 24.dp, vertical = 16.dp),
        contentAlignment = panelAlignment
    ) {
        val panelModifier = Modifier
            .widthIn(min = 272.dp, max = 312.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {} // Consume taps inside card so scrim doesn't dismiss
            )

        when (uiState.activePanel) {
            ActiveOverlayPanel.MENU -> OverlayMenuPanel(
                modifier = panelModifier,
                uiState = uiState,
                liveState = liveState,
                captureRunning = captureRunning,
                callbacks = callbacks
            )
            ActiveOverlayPanel.FILTERS -> OverlayFiltersPanel(
                modifier = panelModifier,
                uiState = uiState,
                presets = dataSnapshot.presets,
                activeBroadFilterKeys = dataSnapshot.activeBroadFilterKeys,
                broadFilterIndex = dataSnapshot.broadFilterIndex,
                callbacks = callbacks
            )
            ActiveOverlayPanel.CALIBRATION -> OverlayCalibrationPanel(
                modifier = panelModifier,
                calibration = calibration,
                shortSidePx = shortSidePx,
                stepPx = calibrationStepPx,
                callbacks = callbacks
            )
            ActiveOverlayPanel.DEV_HUD -> OverlayDevHudPanel(
                modifier = panelModifier,
                liveState = liveState,
                captureRunning = captureRunning,
                devHud = devHud,
                callbacks = callbacks
            )
            ActiveOverlayPanel.SELECTION, ActiveOverlayPanel.NONE -> Unit
        }
    }
}

@Composable
private fun OverlayCardFrame(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(LuxinOverlayColors.PanelSurface)
            .border(width = 1.dp, color = LuxinOverlayColors.GoldBorder, shape = shape)
            .padding(16.dp)
    ) {
        content()
    }
}

@Composable
private fun OverlayPanelHeader(
    title: String,
    onBack: (() -> Unit)? = null,
    onClose: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            HeaderIconButton(icon = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад", onClick = onBack)
            Spacer(Modifier.width(4.dp))
        } else {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(LuxinOverlayColors.GoldAccent)
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = title,
            style = LuxinOverlayTypography.Header,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        HeaderIconButton(icon = Icons.Default.Close, contentDescription = "Закрыть", onClick = onClose)
    }
}

@Composable
private fun HeaderIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = LuxinOverlayColors.CreamSecondary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun OverlayMenuPanel(
    modifier: Modifier,
    uiState: OverlayUiState,
    liveState: LiveTrackingState,
    captureRunning: Boolean,
    callbacks: OverlayPanelCallbacks
) {
    OverlayCardFrame(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OverlayPanelHeader(title = "Luxin", onClose = callbacks.onDismiss)

            // Status summary card
            val statusColor = statusDotColor(uiState.quality)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(LuxinOverlayColors.CardSurface)
                    .border(1.dp, LuxinOverlayColors.GoldBorderSoft, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = uiState.statusHeadline,
                        style = LuxinOverlayTypography.Title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                val detailLine = buildString {
                    uiState.statusDetail?.let { append(it) }
                    val markerCount = when (uiState.screenMode) {
                        OverlayScreenMode.MINIMAP -> uiState.minimapMarkerCount
                        OverlayScreenMode.BIG_MAP -> uiState.bigMapMarkerCount
                        OverlayScreenMode.HIDDEN -> 0
                    }
                    if (uiState.quality == TrackingQuality.TRACKING) {
                        if (isNotEmpty()) append(" · ")
                        append("меток: $markerCount")
                    }
                }
                if (detailLine.isNotEmpty()) {
                    Text(
                        text = detailLine,
                        style = LuxinOverlayTypography.Caption,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Primary CTA: Start / Stop tracker
            val trackerRunning = liveState.enabled
            val ctaEnabled = captureRunning || trackerRunning
            val ctaShape = RoundedCornerShape(12.dp)
            val ctaBg = when {
                !ctaEnabled -> LuxinOverlayColors.CardSurface.copy(alpha = 0.5f)
                trackerRunning -> LuxinOverlayColors.GoldSubtleFill
                else -> LuxinOverlayColors.GoldAccent
            }
            val ctaContentColor = when {
                !ctaEnabled -> LuxinOverlayColors.CreamMuted
                trackerRunning -> LuxinOverlayColors.GoldAccent
                else -> LuxinOverlayColors.PanelSurfaceSolid
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(ctaShape)
                    .background(ctaBg)
                    .border(
                        width = 1.dp,
                        color = if (ctaEnabled) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.Divider,
                        shape = ctaShape
                    )
                    .clickable(enabled = ctaEnabled, onClick = callbacks.onToggleTracker)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (trackerRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = ctaContentColor,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (trackerRunning) "Остановить трекер" else "Запустить трекер",
                    style = LuxinOverlayTypography.Title.copy(color = ctaContentColor)
                )
            }
            if (!captureRunning && !trackerRunning) {
                Text(
                    text = "Запустите захват экрана в приложении, чтобы включить трекер.",
                    style = LuxinOverlayTypography.Caption
                )
            }

            // Layer toggles
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LayerChip(
                    modifier = Modifier.weight(1f),
                    label = "Миникарта",
                    icon = Icons.Default.MyLocation,
                    selected = uiState.preferences.showMinimapMarkers,
                    onClick = callbacks.onToggleMinimapLayer
                )
                LayerChip(
                    modifier = Modifier.weight(1f),
                    label = "Карта",
                    icon = Icons.Default.Map,
                    selected = uiState.preferences.showBigMapMarkers,
                    onClick = callbacks.onToggleBigMapLayer
                )
            }

            HorizontalDivider(color = LuxinOverlayColors.Divider)

            // Secondary menu rows
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MenuActionRow(
                    icon = Icons.Default.FilterList,
                    label = "Фильтры",
                    badge = if (uiState.activePresetCount > 0) "активно: ${uiState.activePresetCount}" else "все",
                    accent = uiState.activePresetCount > 0,
                    onClick = { callbacks.onNavigatePanel(ActiveOverlayPanel.FILTERS) }
                )
                MenuActionRow(
                    icon = Icons.Default.TouchApp,
                    label = "Режим выбора",
                    badge = if (uiState.canEnterSelectionMode) "карта" else "нужна карта",
                    accent = uiState.canEnterSelectionMode,
                    enabled = uiState.canEnterSelectionMode,
                    onClick = { callbacks.onNavigatePanel(ActiveOverlayPanel.SELECTION) }
                )
                MenuActionRow(
                    icon = Icons.Default.GpsFixed,
                    label = "Калибровка кольца",
                    onClick = { callbacks.onNavigatePanel(ActiveOverlayPanel.CALIBRATION) }
                )
                MenuActionRow(
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    label = "Открыть приложение",
                    onClick = callbacks.onOpenApp
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { callbacks.onToggleDeveloperMode(!uiState.preferences.developerMode) }
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Build,
                        contentDescription = null,
                        tint = LuxinOverlayColors.CreamMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "Режим разработчика",
                        style = LuxinOverlayTypography.Body,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = uiState.preferences.developerMode,
                        onCheckedChange = callbacks.onToggleDeveloperMode,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = LuxinOverlayColors.PanelSurfaceSolid,
                            checkedTrackColor = LuxinOverlayColors.GoldAccent,
                            uncheckedThumbColor = LuxinOverlayColors.CreamMuted,
                            uncheckedTrackColor = LuxinOverlayColors.CardSurface
                        )
                    )
                }
                if (uiState.preferences.developerMode) {
                    MenuActionRow(
                        icon = Icons.Default.Build,
                        label = "Инженерный HUD",
                        accent = true,
                        onClick = { callbacks.onNavigatePanel(ActiveOverlayPanel.DEV_HUD) }
                    )
                }
            }

            HorizontalDivider(color = LuxinOverlayColors.Divider)

            // One-tap stop everything
            val dangerShape = RoundedCornerShape(12.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(dangerShape)
                    .background(LuxinOverlayColors.DangerFill)
                    .border(1.dp, LuxinOverlayColors.DangerBorder, dangerShape)
                    .clickable(onClick = callbacks.onStopAll)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Default.PowerSettingsNew,
                    contentDescription = null,
                    tint = LuxinOverlayColors.StatusError,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Выключить всё",
                    style = LuxinOverlayTypography.Title.copy(color = LuxinOverlayColors.StatusError)
                )
            }
        }
    }
}

@Composable
private fun LayerChip(
    modifier: Modifier,
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(12.dp)
    val bg = if (selected) LuxinOverlayColors.GoldSubtleFill else LuxinOverlayColors.CardSurface
    val border = if (selected) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.GoldBorderSoft
    val tint = if (selected) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.CreamMuted

    Row(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = LuxinOverlayTypography.Body.copy(
                color = if (selected) LuxinOverlayColors.CreamText else LuxinOverlayColors.CreamMuted,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MenuActionRow(
    icon: ImageVector,
    label: String,
    badge: String? = null,
    accent: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val tint = when {
        !enabled -> LuxinOverlayColors.CreamMuted.copy(alpha = 0.5f)
        accent -> LuxinOverlayColors.GoldAccent
        else -> LuxinOverlayColors.CreamSecondary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = LuxinOverlayTypography.Body.copy(color = tint),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (!badge.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = badge,
                style = LuxinOverlayTypography.Caption.copy(
                    color = if (accent) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.CreamMuted
                )
            )
        }
    }
}

@Composable
private fun OverlayFiltersPanel(
    modifier: Modifier,
    uiState: OverlayUiState,
    presets: List<FilterPresetSummary>,
    activeBroadFilterKeys: Set<String>,
    broadFilterIndex: BroadFilterIndex,
    callbacks: OverlayPanelCallbacks
) {
    val context = LocalContext.current
    var showPresetsTab by remember { mutableStateOf(false) }
    var expandedGroups by remember { mutableStateOf(setOf("puzzles", "seelie", "chests", "oculi")) }
    val activePresetCount = presets.count { it.enabled }
    val totalActive = activeBroadFilterKeys.size + activePresetCount
    val catalog = broadFilterIndex.catalog

    OverlayCardFrame(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OverlayPanelHeader(
                title = "Фильтры",
                onBack = { callbacks.onNavigatePanel(ActiveOverlayPanel.MENU) },
                onClose = callbacks.onDismiss
            )

            // Layers section
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LayerChip(
                    modifier = Modifier.weight(1f),
                    label = "Миникарта",
                    icon = Icons.Default.MyLocation,
                    selected = uiState.preferences.showMinimapMarkers,
                    onClick = callbacks.onToggleMinimapLayer
                )
                LayerChip(
                    modifier = Modifier.weight(1f),
                    label = "Карта",
                    icon = Icons.Default.Map,
                    selected = uiState.preferences.showBigMapMarkers,
                    onClick = callbacks.onToggleBigMapLayer
                )
            }

            OverlayFilterSwitchRow(
                label = "Собранные приглушённо",
                checked = uiState.preferences.showCollectedDimmed,
                onToggle = callbacks.onToggleShowCollected
            )
            OverlayFilterSwitchRow(
                label = "Направления на миникарте",
                checked = uiState.preferences.showMinimapDirections,
                onToggle = callbacks.onToggleMinimapDirections
            )
            OverlayFilterSwitchRow(
                label = "Кнопка сбора при приближении",
                checked = uiState.preferences.showQuickCollectButton,
                onToggle = callbacks.onToggleQuickCollect
            )

            HorizontalDivider(color = LuxinOverlayColors.Divider)

            // Active status + reset
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (totalActive == 0) "Показаны все метки"
                    else "Активно фильтров: $totalActive",
                    style = LuxinOverlayTypography.Caption,
                    modifier = Modifier.weight(1f)
                )
                if (totalActive > 0) {
                    Text(
                        text = "Показать все",
                        style = LuxinOverlayTypography.Caption.copy(
                            color = LuxinOverlayColors.GoldAccent,
                            fontWeight = FontWeight.SemiBold
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = callbacks.onClearAllFilters)
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
            }

            // Tab switcher: Категории (broad toggles) | Пресеты
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OverlaySegmentTab(
                    modifier = Modifier.weight(1f),
                    label = if (activeBroadFilterKeys.isNotEmpty()) "Категории (${activeBroadFilterKeys.size})" else "Категории",
                    selected = !showPresetsTab,
                    onClick = { showPresetsTab = false }
                )
                OverlaySegmentTab(
                    modifier = Modifier.weight(1f),
                    label = if (activePresetCount > 0) "Пресеты ($activePresetCount)" else "Пресеты",
                    selected = showPresetsTab,
                    onClick = { showPresetsTab = true }
                )
            }

            if (!showPresetsTab) {
                if (catalog.sortedGroups.isEmpty()) {
                    Text(
                        text = "Синхронизируйте базу меток в приложении, чтобы включать категории.",
                        style = LuxinOverlayTypography.Caption
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (group in catalog.sortedGroups) {
                            val groupFilters = catalog.filtersByGroup[group.key].orEmpty()
                            if (groupFilters.isEmpty()) continue
                            val expanded = group.key in expandedGroups
                            val activeInGroup = groupFilters.count {
                                broadFilterIndex.isFilterEffectiveEnabled(it.key, activeBroadFilterKeys)
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(LuxinOverlayColors.CardSurface.copy(alpha = 0.7f))
                                    .clickable {
                                        expandedGroups = if (expanded) expandedGroups - group.key
                                        else expandedGroups + group.key
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = group.titleRu,
                                    style = LuxinOverlayTypography.Title.copy(
                                        color = if (activeInGroup > 0) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.CreamText
                                    ),
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (activeInGroup > 0) {
                                    Text(
                                        text = "$activeInGroup",
                                        style = LuxinOverlayTypography.Mono.copy(color = LuxinOverlayColors.GoldAccent)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                }
                                Icon(
                                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    tint = LuxinOverlayColors.CreamMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            if (expanded) {
                                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    for (filter in groupFilters) {
                                        val isChild = groupFilters.any { filter.key in it.children }
                                        val enabled = broadFilterIndex.isFilterEffectiveEnabled(
                                            filter.key,
                                            activeBroadFilterKeys
                                        )
                                        val iconBitmap = remember(filter.iconKey) {
                                            MapIconRepository.getBitmapForKey(context, filter.iconKey)?.asImageBitmap()
                                        }
                                        val shape = RoundedCornerShape(10.dp)
                                        val bg = if (enabled) LuxinOverlayColors.GoldSubtleFill else LuxinOverlayColors.CardSurface
                                        val border = if (enabled) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.GoldBorderSoft
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = if (isChild) 12.dp else 0.dp)
                                                .heightIn(min = 40.dp)
                                                .clip(shape)
                                                .background(bg)
                                                .border(1.dp, border, shape)
                                                .clickable { callbacks.onToggleBroadFilter(filter.key) }
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            if (iconBitmap != null) {
                                                Image(
                                                    bitmap = iconBitmap,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                                Spacer(Modifier.width(8.dp))
                                            }
                                            Text(
                                                text = filter.titleRu,
                                                style = LuxinOverlayTypography.Body.copy(
                                                    color = if (enabled) LuxinOverlayColors.CreamText else LuxinOverlayColors.CreamSecondary,
                                                    fontWeight = if (enabled || filter.isBroad) FontWeight.SemiBold else FontWeight.Normal
                                                ),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Box(
                                                modifier = Modifier
                                                    .size(18.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (enabled) LuxinOverlayColors.GoldAccent
                                                        else LuxinOverlayColors.PanelSurfaceSolid
                                                    )
                                                    .border(
                                                        1.dp,
                                                        if (enabled) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.GoldBorder,
                                                        CircleShape
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (enabled) {
                                                    Icon(
                                                        imageVector = Icons.Default.Check,
                                                        contentDescription = null,
                                                        tint = LuxinOverlayColors.PanelSurfaceSolid,
                                                        modifier = Modifier.size(12.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                if (presets.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(LuxinOverlayColors.CardSurface)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Пресеты пока не созданы. Соберите свой набор в приложении.",
                            style = LuxinOverlayTypography.Caption
                        )
                        OverlaySmallButton(
                            label = "Настроить в приложении",
                            modifier = Modifier.fillMaxWidth(),
                            accent = true,
                            onClick = callbacks.onOpenApp
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (preset in presets) {
                            val shape = RoundedCornerShape(12.dp)
                            val bg = if (preset.enabled) LuxinOverlayColors.GoldSubtleFill else LuxinOverlayColors.CardSurface
                            val border = if (preset.enabled) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.GoldBorderSoft
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp)
                                    .clip(shape)
                                    .background(bg)
                                    .border(1.dp, border, shape)
                                    .clickable { callbacks.onTogglePreset(preset.id) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (preset.enabled) LuxinOverlayColors.GoldAccent
                                            else LuxinOverlayColors.PanelSurfaceSolid
                                        )
                                        .border(
                                            1.dp,
                                            if (preset.enabled) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.GoldBorder,
                                            CircleShape
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (preset.enabled) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = LuxinOverlayColors.PanelSurfaceSolid,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = preset.name,
                                    style = LuxinOverlayTypography.Body.copy(
                                        color = if (preset.enabled) LuxinOverlayColors.CreamText else LuxinOverlayColors.CreamSecondary,
                                        fontWeight = if (preset.enabled) FontWeight.SemiBold else FontWeight.Normal
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                val badgeCount = if (preset.filterKeys.isNotEmpty() && preset.itemIds.isEmpty()) {
                                    "${preset.filterKeys.size}"
                                } else {
                                    "${preset.itemIds.size + preset.filterKeys.size}"
                                }
                                Text(
                                    text = badgeCount,
                                    style = LuxinOverlayTypography.Mono
                                )
                            }
                        }
                    }
                    OverlaySmallButton(
                        label = "Редактор пресетов в приложении",
                        modifier = Modifier.fillMaxWidth(),
                        onClick = callbacks.onOpenApp
                    )
                }
            }
        }
    }
}

@Composable
private fun OverlaySegmentTab(
    modifier: Modifier,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(10.dp)
    val bg = if (selected) LuxinOverlayColors.GoldSubtleFill else LuxinOverlayColors.CardSurface
    val border = if (selected) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.GoldBorderSoft
    Box(
        modifier = modifier
            .heightIn(min = 36.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = LuxinOverlayTypography.Caption.copy(
                color = if (selected) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.CreamSecondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun OverlayCalibrationPanel(
    modifier: Modifier,
    calibration: RingCalibration,
    shortSidePx: Int,
    stepPx: Int,
    callbacks: OverlayPanelCallbacks
) {
    OverlayCardFrame(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OverlayPanelHeader(
                title = "Калибровка кольца",
                onBack = { callbacks.onNavigatePanel(ActiveOverlayPanel.MENU) },
                onClose = callbacks.onDismiss
            )

            Text(
                text = "центр ${calibration.cx.toInt()}, ${calibration.cy.toInt()} · R ${calibration.r.toInt()} · экран $shortSidePx",
                style = LuxinOverlayTypography.Mono
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OverlaySmallButton("◀", Modifier.weight(1f)) { callbacks.onCalibrationAdjust(-1f, 0f, 0f) }
                OverlaySmallButton("▲", Modifier.weight(1f)) { callbacks.onCalibrationAdjust(0f, -1f, 0f) }
                OverlaySmallButton("▼", Modifier.weight(1f)) { callbacks.onCalibrationAdjust(0f, 1f, 0f) }
                OverlaySmallButton("▶", Modifier.weight(1f)) { callbacks.onCalibrationAdjust(1f, 0f, 0f) }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OverlaySmallButton("R −", Modifier.weight(1f)) { callbacks.onCalibrationAdjust(0f, 0f, -1f) }
                OverlaySmallButton("R +", Modifier.weight(1f)) { callbacks.onCalibrationAdjust(0f, 0f, 1f) }
                OverlaySmallButton("Шаг $stepPx", Modifier.weight(1.2f), accent = true) {
                    callbacks.onCalibrationCycleStep()
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OverlaySmallButton("Сброс", Modifier.weight(1f)) { callbacks.onCalibrationReset() }
                OverlaySmallButton("Готово", Modifier.weight(1f), primary = true) {
                    callbacks.onNavigatePanel(ActiveOverlayPanel.MENU)
                }
            }
        }
    }
}

@Composable
private fun OverlayDevHudPanel(
    modifier: Modifier,
    liveState: LiveTrackingState,
    captureRunning: Boolean,
    devHud: DevHudSnapshot,
    callbacks: OverlayPanelCallbacks
) {
    OverlayCardFrame(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OverlayPanelHeader(
                title = "Инженерный HUD",
                onBack = { callbacks.onNavigatePanel(ActiveOverlayPanel.MENU) },
                onClose = callbacks.onDismiss
            )

            Text(
                text = formatTrackingHud(liveState),
                style = LuxinOverlayTypography.Mono,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(LuxinOverlayColors.CardSurface)
                    .padding(10.dp)
            )

            OverlaySmallButton(
                label = "Точки трекинга: " + if (devHud.showTrackingPoints) "вкл" else "выкл",
                modifier = Modifier.fillMaxWidth(),
                accent = devHud.showTrackingPoints,
                onClick = callbacks.onToggleTrackingPoints
            )
            OverlaySmallButton(
                label = "Экстраполяция: " + if (devHud.predictionEnabled) "вкл" else "выкл",
                modifier = Modifier.fillMaxWidth(),
                accent = devHud.predictionEnabled,
                onClick = callbacks.onTogglePrediction
            )
            OverlaySmallButton(
                label = "Тест-метка и сетка: " + if (devHud.showTestGrid) "вкл" else "выкл",
                modifier = Modifier.fillMaxWidth(),
                accent = devHud.showTestGrid,
                onClick = callbacks.onToggleTestGrid
            )
            if (devHud.showTestGrid) {
                OverlaySmallButton(
                    label = "Тест-метку в центр",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = callbacks.onResetTestPin
                )
            }
            OverlaySmallButton(
                label = "Кольцо проверки утечки: " + if (devHud.showLeakTestRing) "вкл" else "выкл",
                modifier = Modifier.fillMaxWidth(),
                accent = devHud.showLeakTestRing,
                onClick = callbacks.onToggleLeakTestRing
            )

            if (captureRunning) {
                HorizontalDivider(color = LuxinOverlayColors.Divider)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OverlaySmallButton("Снимок", Modifier.weight(1f)) { callbacks.onTakeSnapshot(false) }
                    OverlaySmallButton("Без метки", Modifier.weight(1f)) { callbacks.onTakeSnapshot(true) }
                }
            }

            devHud.latestCapture?.let { res ->
                val text = when {
                    res.error != null -> "Ошибка: ${res.error}"
                    !res.markerChecked -> "Проверка недоступна: ${res.markerCheckNote}"
                    res.overlayLeaked -> "Утечка: ${res.magentaPixelCount} px (${res.width}×${res.height})"
                    else -> "Чисто: ${res.magentaPixelCount} px (${res.width}×${res.height})"
                }
                Text(
                    text = text,
                    style = LuxinOverlayTypography.Caption.copy(
                        color = if (res.error != null || res.overlayLeaked) LuxinOverlayColors.StatusError
                        else LuxinOverlayColors.GoldAccent
                    )
                )
            }
        }
    }
}

@Composable
private fun OverlayFilterSwitchRow(
    label: String,
    checked: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(LuxinOverlayColors.CardSurface)
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = LuxinOverlayTypography.Body,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = { onToggle() },
            colors = SwitchDefaults.colors(
                checkedThumbColor = LuxinOverlayColors.PanelSurfaceSolid,
                checkedTrackColor = LuxinOverlayColors.GoldAccent,
                uncheckedThumbColor = LuxinOverlayColors.CreamMuted,
                uncheckedTrackColor = LuxinOverlayColors.PanelSurfaceSolid
            )
        )
    }
}

@Composable
private fun OverlaySmallButton(
    label: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    primary: Boolean = false,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(10.dp)
    val bg = when {
        primary -> LuxinOverlayColors.GoldAccent
        accent -> LuxinOverlayColors.GoldSubtleFill
        else -> LuxinOverlayColors.CardSurface
    }
    val border = when {
        primary || accent -> LuxinOverlayColors.GoldAccent
        else -> LuxinOverlayColors.GoldBorderSoft
    }
    val textColor = when {
        primary -> LuxinOverlayColors.PanelSurfaceSolid
        accent -> LuxinOverlayColors.GoldAccent
        else -> LuxinOverlayColors.CreamText
    }
    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = LuxinOverlayTypography.Body.copy(
                color = textColor,
                fontWeight = if (primary || accent) FontWeight.SemiBold else FontWeight.Normal
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
