package io.github.d3tal.luxin.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.d3tal.luxin.capture.CaptureService
import io.github.d3tal.luxin.data.FilterPresetSummary
import io.github.d3tal.luxin.data.KongyingCatalogStore
import io.github.d3tal.luxin.data.KongyingMarkerStore
import io.github.d3tal.luxin.data.KongyingSyncManager
import io.github.d3tal.luxin.data.LocalizedNameResolver
import io.github.d3tal.luxin.data.MapIconRepository
import io.github.d3tal.luxin.data.OverlayDataRepository
import io.github.d3tal.luxin.data.db.LocalizedEntityTypes
import io.github.d3tal.luxin.data.wish.WishRepository
import io.github.d3tal.luxin.overlay.GenshinLauncher
import io.github.d3tal.luxin.overlay.OverlayPrefsStore
import io.github.d3tal.luxin.overlay.OverlayService
import io.github.d3tal.luxin.tracker.LiveTrackingStatus
import io.github.d3tal.luxin.ui.dev.DeveloperScreen
import io.github.d3tal.luxin.ui.home.HomeScreen
import io.github.d3tal.luxin.ui.map.MapScreen
import io.github.d3tal.luxin.ui.presets.PresetEditorScreen
import io.github.d3tal.luxin.ui.presets.PresetsScreen
import io.github.d3tal.luxin.ui.progress.AppProgressSummary
import io.github.d3tal.luxin.ui.progress.ProgressScreen
import io.github.d3tal.luxin.ui.progress.ProgressStatsCalculator
import io.github.d3tal.luxin.ui.progress.ProgressSubTab
import io.github.d3tal.luxin.ui.settings.SettingsScreen
import io.github.d3tal.luxin.ui.theme.resolveDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class AppTab(val label: String, val icon: ImageVector) {
    HOME("Главная", Icons.Default.Home),
    MAP("Карта", Icons.Default.Map),
    PRESETS("Пресеты", Icons.Default.Tune),
    PROGRESS("Прогресс", Icons.Default.BarChart),
    SETTINGS("Настройки", Icons.Default.Settings)
}

private sealed interface PresetEditorState {
    data object Creating : PresetEditorState
    data class Editing(val preset: FilterPresetSummary) : PresetEditorState
}

@Composable
fun LuxinApp(appVersionName: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var currentTab by rememberSaveable { mutableStateOf(AppTab.HOME) }
    var progressSubTab by rememberSaveable { mutableStateOf(ProgressSubTab.MAP) }
    var editorState by remember { mutableStateOf<PresetEditorState?>(null) }
    var showDeveloper by rememberSaveable { mutableStateOf(false) }
    var pendingFullSession by remember { mutableStateOf(true) }

    val permissions by AppControllers.permissions.collectAsStateWithLifecycle()
    val appsampleModule by AppControllers.appsampleModule.collectAsStateWithLifecycle()
    val wishModule by AppControllers.wishModule.collectAsStateWithLifecycle()
    val wishSnapshot by WishRepository.snapshot.collectAsStateWithLifecycle()
    val wishSyncState by WishRepository.syncState.collectAsStateWithLifecycle()
    val pack by AppControllers.pack.collectAsStateWithLifecycle()
    val isKongyingSyncing by AppControllers.kongyingSyncing.collectAsStateWithLifecycle()
    val syncSummary by KongyingSyncManager.syncState.collectAsStateWithLifecycle()
    val overlayPrefs by OverlayPrefsStore.state.collectAsStateWithLifecycle()
    val dataSnapshot by OverlayDataRepository.snapshot.collectAsStateWithLifecycle()
    val allMarkers by KongyingMarkerStore.allMarkers.collectAsStateWithLifecycle()
    val catalogAreas by KongyingCatalogStore.areas.collectAsStateWithLifecycle()
    val catalogItems by KongyingCatalogStore.items.collectAsStateWithLifecycle()
    val isOverlayActive by OverlayService.isShowing.collectAsStateWithLifecycle()
    val isCaptureActive by CaptureService.isRunning.collectAsStateWithLifecycle()
    val captureResult by CaptureService.latestResult.collectAsStateWithLifecycle()
    val liveTracking by LiveTrackingStatus.state.collectAsStateWithLifecycle()

    val isKongyingReady = catalogItems.isNotEmpty() && allMarkers.isNotEmpty()
    val darkTheme = resolveDarkTheme(overlayPrefs.appThemeMode)

    // Single background aggregation shared by Home, Presets and Progress tabs.
    var progressSummary by remember { mutableStateOf(AppProgressSummary()) }
    LaunchedEffect(
        allMarkers,
        catalogAreas,
        catalogItems,
        dataSnapshot.version,
        dataSnapshot.manualLocalizedNames,
        dataSnapshot.progressOriginCounts
    ) {
        val ruCatalog = LocalizedNameResolver.ruCatalog(context)
        val iconCatalog = MapIconRepository.catalog(context)
        progressSummary = withContext(Dispatchers.Default) {
            ProgressStatsCalculator.compute(
                markers = allMarkers,
                areas = catalogAreas,
                items = catalogItems,
                presets = dataSnapshot.presets,
                collectedIds = dataSnapshot.collectedMarkerIds,
                hiddenIds = dataSnapshot.hiddenMarkerIds,
                originCounts = dataSnapshot.progressOriginCounts,
                manualOverrides = dataSnapshot.manualLocalizedNames,
                ruCatalog = ruCatalog,
                iconCatalog = iconCatalog,
                broadFilterIndex = dataSnapshot.broadFilterIndex
            )
        }
    }

    // Refresh runtime permissions every time user returns from Android Settings.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                AppControllers.refreshPermissions(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        AppControllers.refreshPermissions(context)
    }

    val referencePackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) AppControllers.importReferencePack(context, uri)
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val full = pendingFullSession
            val shouldTrack = full && AppControllers.pack.value.installed
            CaptureService.start(
                context = context,
                resultCode = result.resultCode,
                data = result.data!!,
                autoStartTracking = shouldTrack
            )
            if (full) {
                if (Settings.canDrawOverlays(context) && !OverlayService.isShowing.value) {
                    OverlayService.start(context)
                }
                val prefs = OverlayPrefsStore.ensureLoaded(context)
                if (prefs.autoLaunchGenshin) {
                    val launched = GenshinLauncher.launch(context)
                    if (!launched) {
                        Toast.makeText(context, "Genshin Impact не найден на устройстве", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(context, "Оверлей запущен", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(context, "Служба захвата запущена", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(context, "Разрешение на захват отклонено", Toast.LENGTH_SHORT).show()
        }
    }

    fun requestMediaProjection(fullSession: Boolean) {
        pendingFullSession = fullSession
        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(mgr.createScreenCaptureIntent())
    }

    fun startFullSession() {
        if (!Settings.canDrawOverlays(context)) {
            Toast.makeText(context, "Сначала включите разрешение «Поверх других окон»", Toast.LENGTH_SHORT).show()
            openOverlayPermissionSettings(context)
            return
        }
        requestMediaProjection(fullSession = true)
    }

    fun stopAllSession() {
        if (OverlayService.isShowing.value) {
            OverlayService.stopAll(context)
        } else {
            if (LiveTrackingStatus.state.value.enabled) {
                CaptureService.stopTracking(context)
            }
            if (CaptureService.isRunning.value) {
                CaptureService.stop(context)
            }
        }
    }

    fun launchPackPicker() {
        referencePackLauncher.launch(REFERENCE_PACK_MIME_TYPES)
    }

    // Full-screen overlay destinations (no extra sub-screen clutter)
    editorState?.let { state ->
        val isCreating = state is PresetEditorState.Creating
        val editing = (state as? PresetEditorState.Editing)?.preset
        PresetEditorScreen(
            initialName = editing?.name.orEmpty(),
            initialItemIds = editing?.itemIds.orEmpty(),
            initialFilterKeys = editing?.filterKeys.orEmpty(),
            isCreating = isCreating,
            allItems = catalogItems,
            allAreas = catalogAreas,
            broadFilterIndex = dataSnapshot.broadFilterIndex,
            broadFilterCounts = progressSummary.broadFilterCounts,
            itemCounts = progressSummary.itemCounts,
            manualOverrides = dataSnapshot.manualLocalizedNames,
            onDismiss = { editorState = null },
            onSave = { name, ids, filterKeys ->
                scope.launch {
                    if (editing != null) {
                        OverlayDataRepository.updatePreset(context, editing.id, name, ids, filterKeys)
                    } else {
                        OverlayDataRepository.createPreset(context, name, ids, filterKeys)
                    }
                    editorState = null
                }
            },
            onRenameItem = { itemId, newName ->
                scope.launch {
                    OverlayDataRepository.setManualLocalizedName(
                        context = context,
                        entityType = LocalizedEntityTypes.ITEM,
                        kongyingId = itemId,
                        name = newName
                    )
                }
            }
        )
        return
    }

    if (showDeveloper) {
        DeveloperScreen(
            developerMode = overlayPrefs.developerMode,
            hasOverlayPermission = permissions.overlay,
            isOverlayActive = isOverlayActive,
            isCaptureActive = isCaptureActive,
            captureResult = captureResult,
            liveTracking = liveTracking,
            pack = pack,
            onRequestOverlayPermission = { openOverlayPermissionSettings(context) },
            onRequestCaptureOnly = { requestMediaProjection(fullSession = false) },
            onImportPack = ::launchPackPicker,
            onBack = { showDeveloper = false }
        )
        return
    }

    val tabContent: @Composable (Modifier) -> Unit = { contentModifier ->
        when (currentTab) {
            AppTab.HOME -> HomeScreen(
                permissions = permissions,
                pack = pack,
                isKongyingReady = isKongyingReady,
                isKongyingSyncing = isKongyingSyncing,
                kongyingError = syncSummary.error,
                isOverlayActive = isOverlayActive,
                isCaptureActive = isCaptureActive,
                liveTracking = liveTracking,
                presets = dataSnapshot.presets,
                activeBroadFilterKeys = dataSnapshot.activeBroadFilterKeys,
                progress = progressSummary,
                wishSummary = wishSnapshot.summary,
                onRequestOverlayPermission = { openOverlayPermissionSettings(context) },
                onRequestNotificationPermission = {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                },
                onSyncKongying = { AppControllers.syncKongying(context) },
                onImportPack = ::launchPackPicker,
                onTogglePreset = { id ->
                    scope.launch { OverlayDataRepository.togglePresetEnabled(context, id) }
                },
                onOpenPresets = { currentTab = AppTab.PRESETS },
                onOpenProgress = {
                    progressSubTab = ProgressSubTab.MAP
                    currentTab = AppTab.PROGRESS
                },
                onOpenWishes = {
                    progressSubTab = ProgressSubTab.WISHES
                    currentTab = AppTab.PROGRESS
                },
                onStartSession = ::startFullSession,
                onStopAll = ::stopAllSession,
                modifier = contentModifier
            )

            AppTab.MAP -> MapScreen(
                allMarkers = allMarkers,
                catalogAreas = catalogAreas,
                catalogItems = catalogItems,
                presets = dataSnapshot.presets,
                activeBroadFilterKeys = dataSnapshot.activeBroadFilterKeys,
                broadFilterIndex = dataSnapshot.broadFilterIndex,
                broadFilterCounts = progressSummary.broadFilterCounts,
                presetCounts = progressSummary.presetCounts,
                activeAllowedItemIds = dataSnapshot.activeAllowedItemIds,
                collectedIds = dataSnapshot.collectedMarkerIds,
                hiddenIds = dataSnapshot.hiddenMarkerIds,
                markerOrigins = dataSnapshot.markerOrigins,
                manualOverrides = dataSnapshot.manualLocalizedNames,
                dataVersion = dataSnapshot.version,
                onToggleBroadFilter = { filterKey ->
                    scope.launch { OverlayDataRepository.toggleBroadFilter(context, filterKey) }
                },
                onClearAllFilters = {
                    scope.launch { OverlayDataRepository.clearAllActiveFilters(context) }
                },
                onTogglePreset = { id ->
                    scope.launch { OverlayDataRepository.togglePresetEnabled(context, id) }
                },
                onSetCollected = { markerId, collected ->
                    scope.launch { OverlayDataRepository.setMarkerCollected(context, markerId, collected) }
                },
                onHideMarker = { markerId ->
                    scope.launch { OverlayDataRepository.setMarkerHidden(context, markerId, true) }
                },
                onOpenSettings = { currentTab = AppTab.SETTINGS },
                modifier = contentModifier
            )

            AppTab.PRESETS -> PresetsScreen(
                presets = dataSnapshot.presets,
                presetCounts = progressSummary.presetCounts,
                hasCatalog = catalogItems.isNotEmpty(),
                onTogglePreset = { id ->
                    scope.launch { OverlayDataRepository.togglePresetEnabled(context, id) }
                },
                onCreatePreset = { editorState = PresetEditorState.Creating },
                onEditPreset = { preset -> editorState = PresetEditorState.Editing(preset) },
                onDeletePreset = { id ->
                    scope.launch { OverlayDataRepository.deletePreset(context, id) }
                },
                onCreateStarterPreset = { kind ->
                    scope.launch {
                        val created = OverlayDataRepository.createStarterPreset(context, kind, catalogItems)
                        if (!created) {
                            Toast.makeText(context, "В каталоге не найдено предметов для «${kind.displayName}»", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onOpenSettings = { currentTab = AppTab.SETTINGS },
                modifier = contentModifier
            )

            AppTab.PROGRESS -> ProgressScreen(
                selectedSubTab = progressSubTab,
                onSelectSubTab = { progressSubTab = it },
                progress = progressSummary,
                broadCatalog = dataSnapshot.broadFilterIndex.catalog,
                activePresets = dataSnapshot.activePresets,
                hiddenCount = dataSnapshot.hiddenMarkerIds.size,
                hasMarkersLoaded = allMarkers.isNotEmpty(),
                appsampleModule = appsampleModule,
                wishSnapshot = wishSnapshot,
                wishSyncState = wishSyncState,
                wishModule = wishModule,
                darkTheme = darkTheme,
                onOpenSettings = { currentTab = AppTab.SETTINGS },
                modifier = contentModifier
            )

            AppTab.SETTINGS -> SettingsScreen(
                prefs = overlayPrefs,
                syncSummary = syncSummary,
                isKongyingSyncing = isKongyingSyncing,
                pack = pack,
                isTrackingActive = liveTracking.enabled,
                appVersionName = appVersionName,
                appsampleModule = appsampleModule,
                wishModule = wishModule,
                onSyncKongying = { AppControllers.syncKongying(context) },
                onImportPack = ::launchPackPicker,
                onOpenProgress = {
                    progressSubTab = ProgressSubTab.MAP
                    currentTab = AppTab.PROGRESS
                },
                onOpenWishes = {
                    progressSubTab = ProgressSubTab.WISHES
                    currentTab = AppTab.PROGRESS
                },
                onOpenDeveloper = { showDeveloper = true },
                modifier = contentModifier
            )
        }
    }

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    if (isLandscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            NavigationRail(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)
            ) {
                Spacer(Modifier.weight(1f))
                for (tab in AppTab.entries) {
                    val selected = currentTab == tab
                    NavigationRailItem(
                        selected = selected,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label, maxLines = 1) },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                }
                Spacer(Modifier.weight(1f))
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End))
            ) {
                tabContent(Modifier.fillMaxSize())
            }
        }
    } else {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = if (currentTab == AppTab.MAP) {
                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
            } else {
                WindowInsets.safeDrawing
            },
            bottomBar = {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    tonalElevation = 0.dp
                ) {
                    for (tab in AppTab.entries) {
                        val selected = currentTab == tab
                        NavigationBarItem(
                            selected = selected,
                            onClick = { currentTab = tab },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label, maxLines = 1) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                }
            }
        ) { innerPadding ->
            tabContent(
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        }
    }
}

private fun openOverlayPermissionSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}")
    )
    context.startActivity(intent)
}
