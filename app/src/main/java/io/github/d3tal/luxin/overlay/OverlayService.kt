package io.github.d3tal.luxin.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.View
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.d3tal.luxin.MainActivity
import io.github.d3tal.luxin.capture.CaptureService
import io.github.d3tal.luxin.data.KongyingCatalogStore
import io.github.d3tal.luxin.data.KongyingMarkerStore
import io.github.d3tal.luxin.data.MarkerPictureLoader
import io.github.d3tal.luxin.data.OverlayDataRepository
import io.github.d3tal.luxin.data.OverlayDataSnapshot
import io.github.d3tal.luxin.tracker.BigMapMarkerFilter
import io.github.d3tal.luxin.tracker.BigMapMarkerWithLayer
import io.github.d3tal.luxin.tracker.BigMapTestInfo
import io.github.d3tal.luxin.tracker.BigMapTrackerModeStore
import io.github.d3tal.luxin.tracker.LiveTrackingState
import io.github.d3tal.luxin.tracker.LiveTrackingStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * System overlay service coordinating:
 * - Passive minimap marker layer ([MinimapMarkerOverlay])
 * - Passive big-map marker layer ([io.github.d3tal.luxin.tracker.BigMapMarkerOverlay])
 * - Draggable edge handle ([OverlayEdgeHandleView])
 * - On-demand Compose menu, calibration, and developer HUD panels ([OverlayPanelHost])
 */
class OverlayService : Service() {

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var windows: OverlayWindowManager? = null
    private var collectorJob: Job? = null

    private val activePanelFlow = MutableStateFlow(ActiveOverlayPanel.NONE)
    private val uiStateFlow = MutableStateFlow(OverlayUiState())
    private val calibrationFlow = MutableStateFlow(RingCalibration.defaultFor(1440))
    private val stepIndexFlow = MutableStateFlow(1)
    private val devHudFlow = MutableStateFlow(DevHudSnapshot())
    private val visibleBigMapMarkersFlow = MutableStateFlow<List<BigMapMarkerWithLayer>>(emptyList())
    private val selectedMarkerFlow = MutableStateFlow<PickedBigMapMarker?>(null)
    private val quickCollectTargetFlow = MutableStateFlow<QuickCollectTarget?>(null)
    private val nearbyQuickCollectFlow = MutableStateFlow<List<QuickCollectTarget>>(emptyList())
    private val quickCollectHintExpandedFlow = MutableStateFlow(false)
    private val quickCollectExpandLeftFlow = MutableStateFlow(false)
    private val hintZoomPayloadFlow = MutableStateFlow<HintZoomPayload?>(null)
    private var manualQuickCollectId: Long? = null
    private val optimisticCollectedIds = HashSet<Long>()

    private var shortSide = 1440
    private var temporarilyHiddenForCapture = false

    companion object {
        const val ACTION_SHOW = "io.github.d3tal.luxin.overlay.ACTION_SHOW"
        const val ACTION_HIDE = "io.github.d3tal.luxin.overlay.ACTION_HIDE"
        const val ACTION_TOGGLE_MENU = "io.github.d3tal.luxin.overlay.ACTION_TOGGLE_MENU"
        const val ACTION_STOP_ALL = "io.github.d3tal.luxin.overlay.ACTION_STOP_ALL"

        private val STEPS_PX = intArrayOf(1, 3, 10, 30)

        @Volatile
        private var instance: OverlayService? = null
        private val mainHandler = Handler(Looper.getMainLooper())

        // Distinctive marker color (bright magenta) used to verify if overlay leaks into capture
        val TEST_MARKER_COLOR = Color.rgb(255, 0, 255)

        private val _isShowing = MutableStateFlow(false)
        val isShowing: StateFlow<Boolean> = _isShowing.asStateFlow()

        @Volatile
        var showTrackingPoints = false
            private set

        /** Diagnostic: world-anchored test marker + Kongying grid drawn from the published big-map geometry. */
        @Volatile
        var showTestGrid = false
            private set

        fun start(context: Context) {
            context.startService(Intent(context, OverlayService::class.java).apply {
                action = ACTION_SHOW
            })
        }

        fun stop(context: Context) {
            context.startService(Intent(context, OverlayService::class.java).apply {
                action = ACTION_HIDE
            })
        }

        fun toggleMenu(context: Context) {
            context.startService(Intent(context, OverlayService::class.java).apply {
                action = ACTION_TOGGLE_MENU
            })
        }

        fun stopAll(context: Context) {
            context.startService(Intent(context, OverlayService::class.java).apply {
                action = ACTION_STOP_ALL
            })
        }

        fun setMarkerTemporaryVisibility(visible: Boolean) {
            mainHandler.post {
                instance?.applyTemporaryCaptureVisibility(visible)
            }
        }

        /** Waits for the UI change, not for a compositor fence; capture must still await a fresh frame. */
        suspend fun setMarkerTemporaryVisibilityAwait(visible: Boolean) = withContext(Dispatchers.Main.immediate) {
            instance?.applyTemporaryCaptureVisibility(visible)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW -> showOverlay()
            ACTION_HIDE -> hideOverlay()
            ACTION_TOGGLE_MENU -> {
                if (windows?.isAttached != true) {
                    showOverlay()
                }
                if (windows?.isAttached == true) {
                    toggleMenuPanel()
                }
            }
            ACTION_STOP_ALL -> stopAllSession()
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val wm = windows ?: return
        if (!wm.isAttached) return
        val (w, h) = wm.displayBounds()
        shortSide = minOf(w, h)
        val updatedCal = MinimapCalibrationStore.load(this, shortSide).constrained(w, h)
        calibrationFlow.value = updatedCal
        wm.updateMinimapCalibration(updatedCal)
        val prefs = OverlayPrefsStore.ensureLoaded(this)
        wm.syncEdgeHandlePosition(prefs.handleSide, prefs.handleYFraction)
        renderAll(
            LiveTrackingStatus.state.value,
            prefs,
            activePanelFlow.value,
            devHudFlow.value,
            OverlayDataRepository.snapshot.value
        )
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            _isShowing.value = false
            LuxinQuickSettingsTile.requestUpdate(this)
            return
        }
        if (windows?.isAttached == true) return

        OverlayDataRepository.ensureStarted(this)
        scope.launch {
            KongyingCatalogStore.restoreFromDiskCacheIfNeeded(this@OverlayService)
            OverlayDataRepository.seedStarterPresetsIfEmpty(this@OverlayService, KongyingCatalogStore.items.value)
        }

        val wm = OverlayWindowManager(this)
        val (w, h) = wm.displayBounds()
        shortSide = minOf(w, h)
        val initialCal = MinimapCalibrationStore.load(this, shortSide).constrained(w, h)
        calibrationFlow.value = initialCal
        val initialPrefs = OverlayPrefsStore.load(this)
        devHudFlow.value = DevHudSnapshot(
            showTrackingPoints = showTrackingPoints,
            predictionEnabled = BigMapTrackerModeStore.drawPrediction(this),
            showTestGrid = showTestGrid,
            showLeakTestRing = false,
            latestCapture = CaptureService.latestResult.value
        )
        uiStateFlow.value = OverlayStateMachine.reduce(
            live = LiveTrackingStatus.state.value,
            preferences = initialPrefs,
            activePanel = ActiveOverlayPanel.NONE
        )

        try {
            wm.attachBaseWindows(
                calibration = initialCal,
                uiStateFlow = uiStateFlow,
                onHandlePositionCommitted = { side, yFrac ->
                    OverlayPrefsStore.update(this) {
                        it.copy(handleSide = side, handleYFraction = yFrac)
                    }
                },
                onToggleMenu = ::toggleMenuPanel
            )
            windows = wm
            _isShowing.value = true
            LuxinQuickSettingsTile.requestUpdate(this)
            startObservers()
        } catch (e: Exception) {
            e.printStackTrace()
            wm.detachAll()
            windows = null
            hideOverlay()
        }
    }

    private fun startObservers() {
        collectorJob?.cancel()
        collectorJob = scope.launch {
            launch {
                CaptureService.latestResult.collect { res ->
                    devHudFlow.value = devHudFlow.value.copy(latestCapture = res)
                }
            }
            launch {
                val baseFlow = combine(
                    LiveTrackingStatus.state,
                    OverlayPrefsStore.state,
                    activePanelFlow,
                    devHudFlow,
                    KongyingMarkerStore.allMarkers
                ) { live, prefs, panel, dev, _ ->
                    RenderInputs(live, prefs, panel, dev, OverlayDataSnapshot())
                }
                combine(baseFlow, OverlayDataRepository.snapshot) { inputs, data ->
                    inputs.copy(data = data)
                }.collect { inputs ->
                    syncPanelAttachment(inputs.panel)
                    renderAll(inputs.live, inputs.prefs, inputs.panel, inputs.dev, inputs.data)
                }
            }
        }
    }

    private data class RenderInputs(
        val live: LiveTrackingState,
        val prefs: OverlayPreferences,
        val panel: ActiveOverlayPanel,
        val dev: DevHudSnapshot,
        val data: OverlayDataSnapshot
    )

    private fun syncPanelAttachment(panel: ActiveOverlayPanel) {
        val wm = windows ?: return
        if (panel == ActiveOverlayPanel.NONE) {
            wm.detachPanel()
        } else {
            wm.attachPanel {
                val uiState by uiStateFlow.collectAsStateWithLifecycle()
                val liveState by LiveTrackingStatus.state.collectAsStateWithLifecycle()
                val dataSnapshot by OverlayDataRepository.snapshot.collectAsStateWithLifecycle()
                val visibleBigMapMarkers by visibleBigMapMarkersFlow.collectAsStateWithLifecycle()
                val selectedMarker by selectedMarkerFlow.collectAsStateWithLifecycle()
                val captureRunning by CaptureService.isRunning.collectAsStateWithLifecycle()
                val calibration by calibrationFlow.collectAsStateWithLifecycle()
                val stepIdx by stepIndexFlow.collectAsStateWithLifecycle()
                val devHud by devHudFlow.collectAsStateWithLifecycle()
                OverlayPanelHost(
                    uiState = uiState,
                    liveState = liveState,
                    dataSnapshot = dataSnapshot,
                    visibleBigMapMarkers = visibleBigMapMarkers,
                    selectedMarker = selectedMarker,
                    captureRunning = captureRunning,
                    calibration = calibration,
                    shortSidePx = shortSide,
                    calibrationStepPx = STEPS_PX[stepIdx],
                    devHud = devHud,
                    callbacks = panelCallbacks
                )
            }
        }
    }

    private val panelCallbacks = OverlayPanelCallbacks(
        onDismiss = {
            selectedMarkerFlow.value = null
            activePanelFlow.value = ActiveOverlayPanel.NONE
        },
        onNavigatePanel = { panel ->
            selectedMarkerFlow.value = null
            activePanelFlow.value = panel
        },
        onToggleTracker = {
            if (LiveTrackingStatus.state.value.enabled) CaptureService.stopTracking(this)
            else CaptureService.startTracking(this)
        },
        onToggleMinimapLayer = {
            OverlayPrefsStore.update(this) { it.copy(showMinimapMarkers = !it.showMinimapMarkers) }
        },
        onToggleMinimapDirections = {
            OverlayPrefsStore.update(this) { it.copy(showMinimapDirections = !it.showMinimapDirections) }
        },
        onToggleQuickCollect = {
            OverlayPrefsStore.update(this) { it.copy(showQuickCollectButton = !it.showQuickCollectButton) }
        },
        onToggleBigMapLayer = {
            OverlayPrefsStore.update(this) { it.copy(showBigMapMarkers = !it.showBigMapMarkers) }
        },
        onToggleShowCollected = {
            OverlayPrefsStore.update(this) { it.copy(showCollectedDimmed = !it.showCollectedDimmed) }
        },
        onToggleBroadFilter = { filterKey ->
            scope.launch { OverlayDataRepository.toggleBroadFilter(this@OverlayService, filterKey) }
        },
        onClearAllFilters = {
            scope.launch { OverlayDataRepository.clearAllActiveFilters(this@OverlayService) }
        },
        onTogglePreset = { presetId ->
            scope.launch { OverlayDataRepository.togglePresetEnabled(this@OverlayService, presetId) }
        },
        onDisableAllPresets = {
            scope.launch { OverlayDataRepository.disableAllPresets(this@OverlayService) }
        },
        onSelectMarker = { picked ->
            selectedMarkerFlow.value = picked
        },
        onToggleMarkerCollected = { markerId, collected ->
            scope.launch { OverlayDataRepository.setMarkerCollected(this@OverlayService, markerId, collected) }
            if (collected && !OverlayPrefsStore.state.value.showCollectedDimmed) {
                selectedMarkerFlow.value = null
            }
        },
        onHideMarker = { markerId ->
            selectedMarkerFlow.value = null
            scope.launch { OverlayDataRepository.setMarkerHidden(this@OverlayService, markerId, true) }
        },
        onToggleDeveloperMode = { enabled ->
            OverlayPrefsStore.update(this) { it.copy(developerMode = enabled) }
            if (!enabled) {
                showTrackingPoints = false
                showTestGrid = false
                windows?.bigMapOverlay?.resetTestPin()
                devHudFlow.value = devHudFlow.value.copy(
                    showTrackingPoints = false,
                    showTestGrid = false,
                    showLeakTestRing = false
                )
                if (activePanelFlow.value == ActiveOverlayPanel.DEV_HUD) {
                    activePanelFlow.value = ActiveOverlayPanel.MENU
                }
            }
        },
        onOpenApp = {
            activePanelFlow.value = ActiveOverlayPanel.NONE
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        },
        onStopAll = ::stopAllSession,
        onCalibrationAdjust = ::adjustCalibration,
        onCalibrationCycleStep = {
            stepIndexFlow.value = (stepIndexFlow.value + 1) % STEPS_PX.size
        },
        onCalibrationReset = ::resetCalibration,
        onToggleTrackingPoints = {
            showTrackingPoints = !showTrackingPoints
            devHudFlow.value = devHudFlow.value.copy(showTrackingPoints = showTrackingPoints)
        },
        onTogglePrediction = {
            val next = !devHudFlow.value.predictionEnabled
            BigMapTrackerModeStore.setDrawPrediction(this, next)
            devHudFlow.value = devHudFlow.value.copy(predictionEnabled = next)
        },
        onToggleTestGrid = {
            showTestGrid = !showTestGrid
            if (!showTestGrid) windows?.bigMapOverlay?.resetTestPin()
            devHudFlow.value = devHudFlow.value.copy(showTestGrid = showTestGrid)
        },
        onResetTestPin = {
            windows?.bigMapOverlay?.resetTestPin()
            renderCurrentState()
        },
        onToggleLeakTestRing = {
            devHudFlow.value = devHudFlow.value.copy(showLeakTestRing = !devHudFlow.value.showLeakTestRing)
        },
        onTakeSnapshot = { hideOverlay ->
            CaptureService.takeSnapshot(this, hideOverlayDuringCapture = hideOverlay)
        }
    )

    private fun renderAll(
        live: LiveTrackingState,
        prefs: OverlayPreferences,
        panel: ActiveOverlayPanel,
        dev: DevHudSnapshot,
        data: OverlayDataSnapshot
    ) {
        val wm = windows ?: return
        val baseState = OverlayStateMachine.reduce(live, prefs, panel)
        if (baseState.activePanel != panel) {
            selectedMarkerFlow.value = null
            activePanelFlow.value = baseState.activePanel
            syncPanelAttachment(baseState.activePanel)
        }
        val allowedItems = data.activeAllowedItemIds

        // 1. Minimap overlay (markers + rim directions + target halo + quick-collect + guides)
        if (!live.enabled) {
            manualQuickCollectId = null
        }
        optimisticCollectedIds.retainAll { it !in data.collectedMarkerIds }
        val effectiveCollectedIds = if (optimisticCollectedIds.isEmpty()) {
            data.collectedMarkerIds
        } else {
            data.collectedMarkerIds + optimisticCollectedIds
        }

        val previousQuickTargetId = quickCollectTargetFlow.value?.record?.id
        val canShowQuickCollect = baseState.shouldShowMinimapMarkers &&
            prefs.showQuickCollectButton &&
            baseState.activePanel == ActiveOverlayPanel.NONE
        if (!canShowQuickCollect) {
            quickCollectHintExpandedFlow.value = false
            hintZoomPayloadFlow.value = null
            manualQuickCollectId = null
        }

        val minimapProjection = if (baseState.shouldShowMinimapMarkers) {
            MinimapMarkerFilter.projectOverlay(
                state = live,
                calibration = calibrationFlow.value,
                displayShortSide = shortSide,
                allowedItemIds = allowedItems,
                collectedMarkerIds = effectiveCollectedIds,
                hiddenMarkerIds = data.hiddenMarkerIds,
                showCollectedDimmed = prefs.showCollectedDimmed,
                includeDirections = prefs.showMinimapDirections,
                includeQuickCollect = canShowQuickCollect,
                previousQuickCollectId = previousQuickTargetId,
                manualQuickCollectId = manualQuickCollectId,
                pinQuickCollectTarget = quickCollectHintExpandedFlow.value
            )
        } else {
            MinimapOverlayProjection()
        }
        val minimapMarkers = minimapProjection.insideMarkers
        val quickTarget = minimapProjection.quickCollectTarget
        if (manualQuickCollectId != null && quickTarget?.record?.id != manualQuickCollectId) {
            manualQuickCollectId = null
        }
        if (quickTarget == null ||
            quickTarget.record.id != previousQuickTargetId ||
            !MarkerPictureLoader.isValidUrl(quickTarget.record.picture)
        ) {
            quickCollectHintExpandedFlow.value = false
            hintZoomPayloadFlow.value = null
        }
        quickCollectTargetFlow.value = quickTarget
        nearbyQuickCollectFlow.value = minimapProjection.nearbyQuickCollectCandidates

        val mmOverlay = wm.minimapOverlay
        if (mmOverlay != null) {
            mmOverlay.setMarkers(
                newMarkers = minimapMarkers,
                newDirections = minimapProjection.directionIndicators,
                targetMarkerId = quickTarget?.record?.id
            )
            mmOverlay.setGuides(
                calibrationGuide = panel == ActiveOverlayPanel.CALIBRATION,
                leakTestRing = prefs.developerMode && dev.showLeakTestRing
            )
            mmOverlay.visibility = if (!temporarilyHiddenForCapture && mmOverlay.hasVisibleContent) {
                View.VISIBLE
            } else {
                View.INVISIBLE
            }
        }

        if (!temporarilyHiddenForCapture && quickTarget != null) {
            val expandLeft = wm.attachQuickCollect(
                calibration = calibrationFlow.value,
                hintExpanded = quickCollectHintExpandedFlow.value
            ) {
                val activeTarget by quickCollectTargetFlow.collectAsStateWithLifecycle()
                val nearby by nearbyQuickCollectFlow.collectAsStateWithLifecycle()
                val snapshot by OverlayDataRepository.snapshot.collectAsStateWithLifecycle()
                val hintExpanded by quickCollectHintExpandedFlow.collectAsStateWithLifecycle()
                val expandToLeft by quickCollectExpandLeftFlow.collectAsStateWithLifecycle()
                val current = activeTarget
                if (current != null) {
                    QuickCollectPill(
                        target = current,
                        nearbyCandidates = nearby,
                        manualOverrides = snapshot.manualLocalizedNames,
                        hintExpanded = hintExpanded,
                        expandToLeft = expandToLeft,
                        onToggleHint = ::handleToggleQuickHint,
                        onOpenZoom = ::handleOpenHintZoom,
                        onSelectNeighbor = ::handleSelectQuickNeighbor,
                        onCollect = { markerId -> handleQuickCollect(markerId) }
                    )
                }
            }
            quickCollectExpandLeftFlow.value = expandLeft
        } else {
            wm.detachQuickCollect()
        }

        val zoomPayload = hintZoomPayloadFlow.value
        if (!temporarilyHiddenForCapture && zoomPayload != null && quickTarget != null) {
            wm.attachHintZoom {
                val currentZoom by hintZoomPayloadFlow.collectAsStateWithLifecycle()
                currentZoom?.let { payload ->
                    QuickCollectHintZoomOverlay(
                        payload = payload,
                        onDismiss = ::handleDismissHintZoom
                    )
                }
            }
        } else {
            wm.detachHintZoom()
        }

        // 2. Big-map overlay (markers + developer test grid/points)
        val bmOverlay = wm.bigMapOverlay
        var bigMapCount = 0
        if (bmOverlay != null) {
            val g = live.bigMapGeometry
            bmOverlay.setDrawMotion(g, live.bigMapGeometryMode, dev.predictionEnabled)
            val layer = live.markerLayer
            val expectedFilterVersion = data.filterVersionKey(prefs.showCollectedDimmed)
            val markers = if (baseState.shouldShowBigMapMarkers && g != null && layer != null) {
                val precomputed = live.visibleBigMapMarkers
                if (precomputed != null && live.bigMapFilterVersion == expectedFilterVersion) {
                    precomputed
                } else {
                    BigMapMarkerFilter.orderForDraw(
                        BigMapMarkerFilter.filterMarkersForBigMap(
                            space = g.space,
                            layerDecision = layer,
                            frameWidth = live.frameWidth,
                            frameHeight = live.frameHeight,
                            geometry = g,
                            allowedItemIds = allowedItems,
                            collectedMarkerIds = data.collectedMarkerIds,
                            hiddenMarkerIds = data.hiddenMarkerIds,
                            showCollectedDimmed = prefs.showCollectedDimmed
                        )
                    )
                }
            } else {
                emptyList()
            }
            bigMapCount = markers.size
            visibleBigMapMarkersFlow.value = markers
            val points = prefs.developerMode && dev.showTrackingPoints &&
                live.screenMode == "big_map" && g != null && g.framePoints.isNotEmpty()
            val test = prefs.developerMode && dev.showTestGrid && live.screenMode == "big_map"
            bmOverlay.setTest(
                if (test) BigMapTestInfo(
                    g, live.bigMapGeometryMode, live.frameAgeMs, live.actualFps,
                    System.nanoTime() / 1_000_000_000.0
                ) else null
            )
            if (g != null && (points || markers.isNotEmpty())) {
                bmOverlay.setMarkers(markers, g, points)
            } else {
                bmOverlay.clear()
            }
            bmOverlay.visibility = if (test || (g != null && (points || markers.isNotEmpty()))) {
                View.VISIBLE
            } else {
                View.INVISIBLE
            }
        }

        // 3. Big-map floating 1-tap toggle button to enter marker selection mode
        val showBigMapSelectButton = !temporarilyHiddenForCapture &&
            baseState.canEnterSelectionMode &&
            baseState.activePanel == ActiveOverlayPanel.NONE &&
            prefs.showBigMapMarkers
        if (showBigMapSelectButton) {
            wm.attachBigMapActionButton {
                BigMapQuickSelectPill(onClick = ::handleEnterBigMapSelection)
            }
        } else {
            wm.detachBigMapActionButton()
        }

        uiStateFlow.value = baseState.copy(
            minimapMarkerCount = minimapMarkers.size,
            bigMapMarkerCount = bigMapCount,
            activePresetCount = data.activeFilterCount
        )
    }

    private fun handleToggleQuickHint() {
        val next = !quickCollectHintExpandedFlow.value
        quickCollectHintExpandedFlow.value = next
        if (!next) {
            hintZoomPayloadFlow.value = null
        }
        renderCurrentState()
    }

    private fun handleOpenHintZoom(pictureUrl: String, title: String) {
        hintZoomPayloadFlow.value = HintZoomPayload(pictureUrl = pictureUrl, title = title)
        renderCurrentState()
    }

    private fun handleDismissHintZoom() {
        hintZoomPayloadFlow.value = null
        renderCurrentState()
    }

    private fun handleSelectQuickNeighbor(markerId: Long) {
        manualQuickCollectId = markerId
        quickCollectHintExpandedFlow.value = false
        hintZoomPayloadFlow.value = null
        renderCurrentState()
    }

    private fun handleEnterBigMapSelection() {
        selectedMarkerFlow.value = null
        activePanelFlow.value = ActiveOverlayPanel.SELECTION
    }

    private fun handleQuickCollect(markerId: Long) {
        optimisticCollectedIds.add(markerId)
        if (manualQuickCollectId == markerId) manualQuickCollectId = null
        quickCollectHintExpandedFlow.value = false
        hintZoomPayloadFlow.value = null
        quickCollectTargetFlow.value = null
        scope.launch {
            OverlayDataRepository.setMarkerCollected(this@OverlayService, markerId, true)
        }
        renderCurrentState()
    }

    private fun renderCurrentState() {
        renderAll(
            LiveTrackingStatus.state.value,
            OverlayPrefsStore.state.value,
            activePanelFlow.value,
            devHudFlow.value,
            OverlayDataRepository.snapshot.value
        )
    }

    private fun toggleMenuPanel() {
        activePanelFlow.value = if (activePanelFlow.value == ActiveOverlayPanel.NONE) {
            ActiveOverlayPanel.MENU
        } else {
            ActiveOverlayPanel.NONE
        }
    }

    private fun adjustCalibration(dxSign: Float, dySign: Float, drSign: Float) {
        val wm = windows ?: return
        val step = STEPS_PX[stepIndexFlow.value].toFloat()
        val (w, h) = wm.displayBounds()
        val next = calibrationFlow.value.moved(dxSign * step, dySign * step, drSign * step)
            .constrained(w, h)
        calibrationFlow.value = next
        MinimapCalibrationStore.save(this, next, shortSide)
        wm.updateMinimapCalibration(next)
        renderCurrentState()
    }

    private fun resetCalibration() {
        val wm = windows ?: return
        val next = MinimapCalibrationStore.reset(this, shortSide)
        calibrationFlow.value = next
        wm.updateMinimapCalibration(next)
        renderCurrentState()
    }

    private fun applyTemporaryCaptureVisibility(visible: Boolean) {
        temporarilyHiddenForCapture = !visible
        windows?.setMinimapTemporaryVisibility(visible)
    }

    private fun stopAllSession() {
        CaptureService.stopTracking(this)
        CaptureService.stop(this)
        hideOverlay()
    }

    private fun hideOverlay() {
        collectorJob?.cancel()
        collectorJob = null
        showTrackingPoints = false
        showTestGrid = false
        temporarilyHiddenForCapture = false
        selectedMarkerFlow.value = null
        quickCollectTargetFlow.value = null
        nearbyQuickCollectFlow.value = emptyList()
        quickCollectHintExpandedFlow.value = false
        quickCollectExpandLeftFlow.value = false
        hintZoomPayloadFlow.value = null
        manualQuickCollectId = null
        optimisticCollectedIds.clear()
        visibleBigMapMarkersFlow.value = emptyList()
        activePanelFlow.value = ActiveOverlayPanel.NONE
        windows?.detachAll()
        windows = null
        _isShowing.value = false
        LuxinQuickSettingsTile.requestUpdate(this)
        stopSelf()
    }

    override fun onDestroy() {
        instance = null
        scope.cancel()
        hideOverlay()
        super.onDestroy()
    }
}
