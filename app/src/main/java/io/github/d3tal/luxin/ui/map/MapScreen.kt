package io.github.d3tal.luxin.ui.map

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.d3tal.luxin.data.FilterPresetSummary
import io.github.d3tal.luxin.data.KongyingArea
import io.github.d3tal.luxin.data.KongyingItem
import io.github.d3tal.luxin.data.KongyingMarkerStore
import io.github.d3tal.luxin.data.LocalMarkerRecord
import io.github.d3tal.luxin.data.LocalizedNameResolver
import io.github.d3tal.luxin.data.MapIconRepository
import io.github.d3tal.luxin.data.MarkerPictureLoader
import io.github.d3tal.luxin.data.db.ProgressOrigins
import io.github.d3tal.luxin.data.filters.BroadFilterIndex
import io.github.d3tal.luxin.ui.components.ChipShape
import io.github.d3tal.luxin.ui.components.SectionLabel
import io.github.d3tal.luxin.ui.progress.CountPair
import io.github.d3tal.luxin.ui.theme.LuxinColors
import io.github.d3tal.luxin.ui.theme.LuxinPalette
import io.github.d3tal.luxin.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ovh.plrapps.mapcompose.api.BoundingBox
import ovh.plrapps.mapcompose.api.addLayer
import ovh.plrapps.mapcompose.api.addMarker
import ovh.plrapps.mapcompose.api.onMarkerClick
import ovh.plrapps.mapcompose.api.onTap
import ovh.plrapps.mapcompose.api.referentialSnapshotFlow
import ovh.plrapps.mapcompose.api.removeMarker
import ovh.plrapps.mapcompose.api.scale
import ovh.plrapps.mapcompose.api.scrollTo
import ovh.plrapps.mapcompose.api.setLayerOpacity
import ovh.plrapps.mapcompose.api.setMapBackground
import ovh.plrapps.mapcompose.api.visibleBoundingBox
import ovh.plrapps.mapcompose.ui.MapUI
import ovh.plrapps.mapcompose.ui.layout.Fit
import ovh.plrapps.mapcompose.ui.state.MapState

private val MapCanvasBackground = Color(0xFF0E0D12)
private val ImportedBadgeColor = Color(0xFF4FC3F7)
private const val MARKER_ID_PREFIX = "m_"
private const val OVERLAY_ID_PREFIX = "ov_"

private data class MarkerRenderKey(
    val isCollected: Boolean,
    val isImported: Boolean,
    val isOnSelectedLayer: Boolean,
    val isSelected: Boolean,
    val iconId: Long,
    val emphasizeCollected: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(
    allMarkers: List<LocalMarkerRecord>,
    catalogAreas: List<KongyingArea>,
    catalogItems: List<KongyingItem>,
    presets: List<FilterPresetSummary>,
    activeBroadFilterKeys: Set<String>,
    broadFilterIndex: BroadFilterIndex,
    broadFilterCounts: Map<String, CountPair>,
    presetCounts: Map<Long, CountPair>,
    activeAllowedItemIds: Set<Long>?,
    collectedIds: Set<Long>,
    hiddenIds: Set<Long>,
    markerOrigins: Map<Long, String>,
    manualOverrides: Map<Pair<String, Long>, String>,
    dataVersion: Long,
    onToggleBroadFilter: (String) -> Unit,
    onClearAllFilters: () -> Unit,
    onTogglePreset: (Long) -> Unit,
    onSetCollected: (Long, Boolean) -> Unit,
    onHideMarker: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ruCatalog = remember { LocalizedNameResolver.ruCatalog(context) }
    val iconCatalog = remember { MapIconRepository.catalog(context) }

    var spaceCode by rememberSaveable { mutableStateOf(KongyingMapSpaces.TEYVAT.code) }
    val space = remember(spaceCode) { KongyingMapSpaces.findByCode(spaceCode) ?: KongyingMapSpaces.TEYVAT }

    var collectedFilter by rememberSaveable { mutableStateOf(CollectedFilter.UNCOLLECTED) }
    var layerModeKey by rememberSaveable { mutableStateOf("surface") }
    var selectedLevelId by rememberSaveable { mutableStateOf<String?>(null) }
    val layerMode: MapLayerMode = remember(layerModeKey, selectedLevelId) {
        when {
            layerModeKey == "all" -> MapLayerMode.All
            layerModeKey == "level" && !selectedLevelId.isNullOrBlank() -> MapLayerMode.Level(selectedLevelId!!)
            else -> MapLayerMode.Surface
        }
    }

    var selectedMarkerId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showSpaceSheet by remember { mutableStateOf(false) }
    var showLayerSheet by remember { mutableStateOf(false) }
    var showPresetSheet by remember { mutableStateOf(false) }
    var zoomedPicture by remember { mutableStateOf<Bitmap?>(null) }

    var layerCatalog by remember { mutableStateOf(KongyingLayerCatalog.EMPTY) }
    LaunchedEffect(Unit) {
        layerCatalog = KongyingLayerCatalogStore.load(context)
    }

    val spaceGroups = remember(layerCatalog, space.code) {
        layerCatalog.groupsForSpace(space.code)
    }

    // Track current viewport center in Kongying coordinates for nearby floor grouping.
    var viewportCenter by remember(space.code) {
        mutableStateOf(space.defaultCenterX to space.defaultCenterY)
    }
    var viewportTick by remember(space.code) { mutableIntStateOf(0) }
    var wasTruncated by remember(space.code) { mutableStateOf(false) }
    var matchingCount by remember(space.code) { mutableIntStateOf(0) }

    val itemsById = remember(catalogItems) { catalogItems.associateBy { it.id } }
    val areasById = remember(catalogAreas) { catalogAreas.associateBy { it.id } }

    // Create MapState per space and shut it down cleanly when switching spaces or leaving tab.
    val mapHolder = remember(space.code) {
        var baseLayerId = ""
        val state = MapState(
            levelCount = KongyingMapSpace.LEVEL_COUNT,
            fullWidth = space.fullWidth,
            fullHeight = space.fullHeight,
            tileSize = KongyingMapSpace.TILE_SIZE,
            workerCount = 16
        ) {
            scroll(
                x = space.markerToNormalizedX(space.defaultCenterX).coerceIn(0.0, 1.0),
                y = space.markerToNormalizedY(space.defaultCenterY).coerceIn(0.0, 1.0)
            )
            scale(space.defaultScale)
            maxScale(3f)
            minimumScaleMode(Fit)
        }.apply {
            setMapBackground(MapCanvasBackground)
            baseLayerId = addLayer(KongyingTileClient.providerFor(context, space))
            onMarkerClick { id, _, _ ->
                if (id.startsWith(MARKER_ID_PREFIX)) {
                    selectedMarkerId = id.removePrefix(MARKER_ID_PREFIX).toLongOrNull()
                }
            }
            onTap { _, _ ->
                selectedMarkerId = null
            }
        }
        state to baseLayerId
    }
    val mapState = mapHolder.first
    val baseLayerId = mapHolder.second

    DisposableEffect(mapState) {
        onDispose { mapState.shutdown() }
    }

    // Track rendered marker/overlay ids inside the active MapState for incremental diffing.
    val renderedMarkers = remember(mapState) { HashMap<Long, MarkerRenderKey>() }
    val renderedOverlayIds = remember(mapState) { ArrayList<String>() }

    // Dim base tiles and mount underground overlay images when a specific level is active.
    LaunchedEffect(mapState, layerMode, layerCatalog) {
        for (oid in renderedOverlayIds) {
            mapState.removeMarker(oid)
        }
        renderedOverlayIds.clear()

        val activeLevel = (layerMode as? MapLayerMode.Level)?.let { layerCatalog.levelById[it.levelId] }
        mapState.setLayerOpacity(baseLayerId, if (activeLevel != null) 0.42f else 1f)

        if (activeLevel != null) {
            activeLevel.chunks.forEachIndexed { idx, chunk ->
                val oid = "${OVERLAY_ID_PREFIX}${activeLevel.id}_${idx}"
                renderedOverlayIds.add(oid)
                val nx = space.markerToNormalizedX(chunk.bounds.minX)
                val ny = space.markerToNormalizedY(chunk.bounds.minY)
                mapState.addMarker(
                    id = oid,
                    x = nx,
                    y = ny,
                    relativeOffset = Offset(0f, 0f),
                    zIndex = -10f,
                    clickable = false,
                    isConstrainedInBounds = false
                ) {
                    UndergroundOverlayChunkView(
                        url = chunk.url,
                        widthUnits = chunk.bounds.width,
                        heightUnits = chunk.bounds.height,
                        scale = mapState.scale
                    )
                }
            }
        }
    }

    // Debounce viewport pan/zoom events without experimental FlowPreview.
    LaunchedEffect(mapState) {
        mapState.referentialSnapshotFlow().collectLatest {
            delay(100)
            viewportTick++
        }
    }

    // Query spatial index off the main thread and incrementally diff MapCompose markers.
    val emphasizeCollected = collectedFilter == CollectedFilter.COLLECTED || collectedFilter == CollectedFilter.IMPORTED
    LaunchedEffect(
        mapState,
        space.code,
        viewportTick,
        allMarkers,
        dataVersion,
        collectedFilter,
        layerMode,
        selectedMarkerId
    ) {
        if (allMarkers.isEmpty()) {
            for (id in renderedMarkers.keys.toList()) {
                mapState.removeMarker("$MARKER_ID_PREFIX$id")
            }
            renderedMarkers.clear()
            matchingCount = 0
            wasTruncated = false
            return@LaunchedEffect
        }

        val bbox = mapState.visibleBoundingBox()
        val padX = (bbox.xRight - bbox.xLeft) * 0.2
        val padY = (bbox.yBottom - bbox.yTop) * 0.2
        val minX = space.normalizedToMarkerX(bbox.xLeft - padX)
        val maxX = space.normalizedToMarkerX(bbox.xRight + padX)
        val minY = space.normalizedToMarkerY(bbox.yTop - padY)
        val maxY = space.normalizedToMarkerY(bbox.yBottom + padY)
        val cx = (minX + maxX) * 0.5
        val cy = (minY + maxY) * 0.5
        viewportCenter = cx to cy

        val result = withContext(Dispatchers.Default) {
            val rectMarkers = KongyingMarkerStore.markersInRect(space.code, minX, minY, maxX, maxY)
            val filtered = MapMarkerFilter.filter(
                candidates = rectMarkers,
                centerX = cx,
                centerY = cy,
                allowedItemIds = activeAllowedItemIds,
                collectedIds = collectedIds,
                hiddenIds = hiddenIds,
                markerOrigins = markerOrigins,
                collectedFilter = collectedFilter,
                layerMode = layerMode,
                selectedMarkerId = selectedMarkerId
            )
            // Keep selected marker visible even if temporarily panned out of rect padding.
            val selId = selectedMarkerId
            if (selId != null && filtered.markers.none { it.record.id == selId }) {
                val rec = KongyingMarkerStore.markerById(selId)
                if (rec != null && rec.space.equals(space.code, ignoreCase = true) && rec.id !in hiddenIds) {
                    val isCol = rec.id in collectedIds
                    val orig = if (isCol) markerOrigins[rec.id] ?: ProgressOrigins.MANUAL else null
                    val extra = MapMarkerItem(
                        record = rec,
                        isCollected = isCol,
                        origin = orig,
                        isImported = orig != null && ProgressOrigins.isImport(orig),
                        isOnSelectedLayer = true
                    )
                    filtered.copy(markers = filtered.markers + extra)
                } else filtered
            } else filtered
        }

        matchingCount = result.totalMatching
        wasTruncated = result.wasTruncated

        val nextIds = HashSet<Long>(result.markers.size * 2)
        for (item in result.markers) {
            val id = item.record.id
            nextIds.add(id)
            val key = MarkerRenderKey(
                isCollected = item.isCollected,
                isImported = item.isImported,
                isOnSelectedLayer = item.isOnSelectedLayer,
                isSelected = id == selectedMarkerId,
                iconId = item.record.iconId,
                emphasizeCollected = emphasizeCollected
            )
            val prev = renderedMarkers[id]
            if (prev != key) {
                val markerTag = "$MARKER_ID_PREFIX$id"
                if (prev != null) {
                    mapState.removeMarker(markerTag)
                }
                renderedMarkers[id] = key
                val z = when {
                    key.isSelected -> 5f
                    key.isImported && !key.isCollected -> 3f
                    key.isOnSelectedLayer && !key.isCollected -> 2f
                    key.isOnSelectedLayer -> 1f
                    else -> 0f
                }
                mapState.addMarker(
                    id = markerTag,
                    x = space.markerToNormalizedX(item.record.x),
                    y = space.markerToNormalizedY(item.record.y),
                    relativeOffset = Offset(-0.5f, -0.5f),
                    zIndex = z,
                    clickable = true,
                    isConstrainedInBounds = false
                ) {
                    MapMarkerPin(
                        iconId = key.iconId,
                        isCollected = key.isCollected,
                        isImported = key.isImported,
                        isOnSelectedLayer = key.isOnSelectedLayer,
                        isSelected = key.isSelected,
                        emphasizeCollected = key.emphasizeCollected
                    )
                }
            }
        }

        val iterator = renderedMarkers.keys.iterator()
        while (iterator.hasNext()) {
            val oldId = iterator.next()
            if (oldId !in nextIds) {
                mapState.removeMarker("$MARKER_ID_PREFIX$oldId")
                iterator.remove()
            }
        }
    }

    val selectedMarker = remember(selectedMarkerId, allMarkers) {
        selectedMarkerId?.let { KongyingMarkerStore.markerById(it) }
    }

    val currentLayerLabel = remember(layerMode, layerCatalog, ruCatalog, space.code) {
        when (layerMode) {
            MapLayerMode.Surface -> "Поверхность"
            MapLayerMode.All -> "Все слои"
            is MapLayerMode.Level -> layerCatalog.levelLabel(layerMode.levelId, ruCatalog, space.code)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Full-bleed MapCompose canvas
        MapUI(
            modifier = Modifier.fillMaxSize(),
            state = mapState
        )

        // Floating top controls: space selector, presets toggle, and CollectedFilter chips
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(top = Spacing.s),
            verticalArrangement = Arrangement.spacedBy(Spacing.s)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.m),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Space selector pill
                Box(modifier = Modifier.weight(1f)) {
                    FloatingPill(onClick = { showSpaceSheet = true }) {
                        Icon(
                            imageVector = Icons.Default.Public,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(Spacing.s))
                        Text(
                            text = space.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Выбрать пространство",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Active filters quick pill (broad categories + presets)
                val activeFilterCount = activeBroadFilterKeys.size + presets.count { it.enabled }
                FloatingPill(
                    onClick = { showPresetSheet = true },
                    highlighted = activeFilterCount > 0
                ) {
                    Icon(
                        imageVector = Icons.Default.FilterList,
                        contentDescription = null,
                        tint = if (activeFilterCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (activeFilterCount > 0) "Фильтры: $activeFilterCount" else "Фильтры",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1
                    )
                }
            }

            // Collected state filter row: Несобранные / Все / Собранные / Из импорта
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = Spacing.m),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s)
            ) {
                items(CollectedFilter.entries, key = { it.name }) { filter ->
                    val selected = collectedFilter == filter
                    FilterChip(
                        selected = selected,
                        onClick = { collectedFilter = filter },
                        shape = ChipShape,
                        leadingIcon = if (filter == CollectedFilter.IMPORTED) {
                            {
                                Icon(
                                    imageVector = Icons.Default.FileDownload,
                                    contentDescription = null,
                                    tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else ImportedBadgeColor,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        } else null,
                        label = { Text(filter.label, maxLines = 1) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f),
                            labelColor = MaterialTheme.colorScheme.onSurface,
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = LuxinColors.extra.goldBorder.copy(alpha = 0.28f),
                            selectedBorderColor = MaterialTheme.colorScheme.primary
                        )
                    )
                }
            }

            if (wasTruncated) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f),
                    border = BorderStroke(1.dp, LuxinColors.extra.goldBorder.copy(alpha = 0.3f)),
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text(
                        text = "Показано ${MapMarkerFilter.DEFAULT_MAX_MARKERS} из $matchingCount — приблизьте карту",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = Spacing.m, vertical = 4.dp)
                    )
                }
            }
        }

        // Empty-catalog hint banner
        if (allMarkers.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.94f),
                border = BorderStroke(1.dp, LuxinColors.extra.goldBorder.copy(alpha = 0.3f)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = Spacing.l, vertical = Spacing.l)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Spacing.m),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.m)
                ) {
                    Text(
                        text = "База меток не загружена — отображается только карта.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onOpenSettings) {
                        Text("Загрузить")
                    }
                }
            }
        }

        // Floating floor / layer switcher button (shown when space has underground layers)
        if (spaceGroups.isNotEmpty() && selectedMarker == null) {
            FloatingPill(
                onClick = { showLayerSheet = true },
                highlighted = layerMode is MapLayerMode.Level,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = Spacing.m, bottom = if (allMarkers.isEmpty()) 88.dp else Spacing.l)
            ) {
                Icon(
                    imageVector = Icons.Default.Layers,
                    contentDescription = null,
                    tint = if (layerMode is MapLayerMode.Level) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(Spacing.s))
                Text(
                    text = currentLayerLabel,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 2.dp)
                )
            }
        }

        // Selected marker detail card
        if (selectedMarker != null) {
            val isCollected = selectedMarker.id in collectedIds
            val origin = if (isCollected) markerOrigins[selectedMarker.id] ?: ProgressOrigins.MANUAL else null
            val item = itemsById[selectedMarker.itemId]
            val area = areasById[selectedMarker.areaId]
            val title = LocalizedNameResolver.resolveMarkerTitle(
                record = selectedMarker,
                item = item,
                manualOverrides = manualOverrides,
                ruCatalog = ruCatalog,
                iconCatalog = iconCatalog
            )
            val secondarySubtitle = LocalizedNameResolver.resolveMarkerSecondaryLabels(
                record = selectedMarker,
                itemLookup = { id -> itemsById[id] },
                manualOverrides = manualOverrides,
                ruCatalog = ruCatalog,
                iconCatalog = iconCatalog
            ).joinToString(" · ").takeIf { it.isNotEmpty() }
            val areaName = if (area != null) {
                LocalizedNameResolver.resolveAreaName(area, manualOverrides, ruCatalog)
            } else {
                space.displayName
            }
            val levelName = selectedMarker.levels.firstOrNull()?.let { lid ->
                layerCatalog.levelLabel(lid, ruCatalog, space.code)
            } ?: if (selectedMarker.isUnderground) "Подземелье" else null

            MarkerDetailCard(
                marker = selectedMarker,
                title = title,
                secondarySubtitle = secondarySubtitle,
                areaName = areaName,
                levelName = levelName,
                isCollected = isCollected,
                origin = origin,
                canSwitchToLevel = selectedMarker.levels.firstOrNull()?.let { lid ->
                    layerCatalog.levelById.containsKey(lid) &&
                        (layerMode as? MapLayerMode.Level)?.levelId != lid
                } == true,
                onSwitchToLevel = {
                    val lid = selectedMarker.levels.firstOrNull() ?: return@MarkerDetailCard
                    selectedLevelId = lid
                    layerModeKey = "level"
                },
                onToggleCollected = { onSetCollected(selectedMarker.id, !isCollected) },
                onHide = {
                    onHideMarker(selectedMarker.id)
                    selectedMarkerId = null
                },
                onZoomPicture = { bmp -> zoomedPicture = bmp },
                onClose = { selectedMarkerId = null },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = Spacing.m, vertical = Spacing.m)
            )
        }
    }

    // Space picker sheet
    if (showSpaceSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSpaceSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ) {
            SpacePickerSheetContent(
                currentCode = space.code,
                onSelect = { chosen ->
                    spaceCode = chosen.code
                    layerModeKey = "surface"
                    selectedLevelId = null
                    selectedMarkerId = null
                    showSpaceSheet = false
                }
            )
        }
    }

    // Layer / floor picker sheet
    if (showLayerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showLayerSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ) {
            val nearbyGroups = remember(layerCatalog, space.code, viewportCenter) {
                layerCatalog.groupsNear(space.code, viewportCenter.first, viewportCenter.second, radius = 3000.0)
            }
            val nearbyIds = remember(nearbyGroups) { nearbyGroups.mapTo(HashSet()) { "${it.areaCode}:${it.id}" } }
            val otherGroups = remember(spaceGroups, nearbyIds) {
                spaceGroups.filterNot { "${it.areaCode}:${it.id}" in nearbyIds }
            }
            LayerPickerSheetContent(
                layerMode = layerMode,
                nearbyGroups = nearbyGroups,
                otherGroups = otherGroups,
                catalog = layerCatalog,
                ruCatalog = ruCatalog,
                onSelectSurface = {
                    layerModeKey = "surface"
                    selectedLevelId = null
                    showLayerSheet = false
                },
                onSelectAll = {
                    layerModeKey = "all"
                    selectedLevelId = null
                    showLayerSheet = false
                },
                onSelectLevel = { level ->
                    selectedLevelId = level.id
                    layerModeKey = "level"
                    showLayerSheet = false
                    level.bounds?.let { b ->
                        scope.launch {
                            val currentBox = mapState.visibleBoundingBox()
                            val curMinX = space.normalizedToMarkerX(currentBox.xLeft)
                            val curMaxX = space.normalizedToMarkerX(currentBox.xRight)
                            val curMinY = space.normalizedToMarkerY(currentBox.yTop)
                            val curMaxY = space.normalizedToMarkerY(currentBox.yBottom)
                            if (!b.intersects(curMinX, curMinY, curMaxX, curMaxY)) {
                                mapState.scrollTo(
                                    area = BoundingBox(
                                        xLeft = space.markerToNormalizedX(b.minX - 150.0),
                                        yTop = space.markerToNormalizedY(b.minY - 150.0),
                                        xRight = space.markerToNormalizedX(b.maxX + 150.0),
                                        yBottom = space.markerToNormalizedY(b.maxY + 150.0)
                                    )
                                )
                            }
                        }
                    }
                }
            )
        }
    }

    // Broad categories + presets filter sheet
    if (showPresetSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPresetSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ) {
            MapFilterSheetContent(
                presets = presets,
                presetCounts = presetCounts,
                activeBroadFilterKeys = activeBroadFilterKeys,
                broadFilterIndex = broadFilterIndex,
                broadFilterCounts = broadFilterCounts,
                onToggleBroadFilter = onToggleBroadFilter,
                onTogglePreset = onTogglePreset,
                onClearAllFilters = onClearAllFilters
            )
        }
    }

    // Full-screen hint screenshot preview
    zoomedPicture?.let { bmp ->
        Dialog(
            onDismissRequest = { zoomedPicture = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.92f))
                    .clickable { zoomedPicture = null },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Скриншот подсказки",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Spacing.m)
                )
            }
        }
    }
}

@Composable
private fun UndergroundOverlayChunkView(
    url: String,
    widthUnits: Double,
    heightUnits: Double,
    scale: Float
) {
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(url) {
        bitmap = KongyingTileClient.loadOverlayBitmap(context, url)
    }
    val bmp = bitmap ?: return
    val density = LocalDensity.current
    val widthDp = with(density) { (widthUnits * scale).toFloat().coerceAtLeast(1f).toDp() }
    val heightDp = with(density) { (heightUnits * scale).toFloat().coerceAtLeast(1f).toDp() }
    Image(
        bitmap = bmp.asImageBitmap(),
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier = Modifier.size(width = widthDp, height = heightDp)
    )
}

@Composable
private fun MapMarkerPin(
    iconId: Long,
    isCollected: Boolean,
    isImported: Boolean,
    isOnSelectedLayer: Boolean,
    isSelected: Boolean,
    emphasizeCollected: Boolean
) {
    val context = LocalContext.current
    val iconBitmap = remember(iconId) {
        MapIconRepository.getBitmapForIconId(context, iconId)?.asImageBitmap()
    }

    val pinAlpha = when {
        isSelected -> 1f
        !isOnSelectedLayer -> 0.42f
        isCollected && !emphasizeCollected -> 0.52f
        else -> 1f
    }

    val outerSize = if (isSelected) 40.dp else 32.dp
    val circleSize = if (isSelected) 36.dp else 28.dp
    val borderColor = when {
        isSelected -> LuxinPalette.DarkGold
        isImported && isCollected -> ImportedBadgeColor
        isCollected -> LuxinPalette.Success
        else -> LuxinPalette.DarkGold.copy(alpha = 0.65f)
    }
    val borderWidth = if (isSelected) 2.5.dp else 1.5.dp

    Box(
        modifier = Modifier
            .size(outerSize)
            .alpha(pinAlpha),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(circleSize)
                .clip(CircleShape)
                .background(Color(0xE61C1B22))
                .border(borderWidth, borderColor, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(if (isSelected) 24.dp else 19.dp)
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Place,
                    contentDescription = null,
                    tint = LuxinPalette.DarkGold,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // Visual badge for imported markers (Stage 6A.2)
        if (isImported && isCollected) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(13.dp)
                    .clip(CircleShape)
                    .background(ImportedBadgeColor)
                    .border(1.5.dp, Color(0xFF141319), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.FileDownload,
                    contentDescription = "Из импорта",
                    tint = Color(0xFF0E0D12),
                    modifier = Modifier.size(8.dp)
                )
            }
        }

        // Collected check dot
        if (isCollected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(LuxinPalette.Success)
                    .border(1.5.dp, Color(0xFF141319), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Собрано",
                    tint = Color(0xFF0E0D12),
                    modifier = Modifier.size(8.dp)
                )
            }
        }
    }
}

@Composable
private fun FloatingPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    content: @Composable RowScope.() -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 42.dp),
        shape = CircleShape,
        color = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.96f)
        } else {
            MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.94f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (highlighted) MaterialTheme.colorScheme.primary else LuxinColors.extra.goldBorder.copy(alpha = 0.35f)
        ),
        shadowElevation = 4.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s),
            verticalAlignment = Alignment.CenterVertically
        ) {
            content()
        }
    }
}

@Composable
private fun MarkerDetailCard(
    marker: LocalMarkerRecord,
    title: String,
    secondarySubtitle: String?,
    areaName: String,
    levelName: String?,
    isCollected: Boolean,
    origin: String?,
    canSwitchToLevel: Boolean,
    onSwitchToLevel: () -> Unit,
    onToggleCollected: () -> Unit,
    onHide: () -> Unit,
    onZoomPicture: (Bitmap) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val iconBitmap = remember(marker.iconId) {
        MapIconRepository.getBitmapForIconId(context, marker.iconId)?.asImageBitmap()
    }
    val hasPicture = MarkerPictureLoader.isValidUrl(marker.picture)
    var pictureBitmap by remember(marker.picture) {
        mutableStateOf(if (hasPicture) MarkerPictureLoader.getCached(marker.picture) else null)
    }
    var pictureLoading by remember(marker.picture) {
        mutableStateOf(hasPicture && pictureBitmap == null)
    }
    LaunchedEffect(marker.picture) {
        if (hasPicture && pictureBitmap == null) {
            pictureLoading = true
            pictureBitmap = MarkerPictureLoader.load(context, marker.picture)
            pictureLoading = false
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.97f),
        border = BorderStroke(1.dp, LuxinColors.extra.goldBorder.copy(alpha = 0.35f)),
        shadowElevation = 8.dp
    ) {
        Column(
            modifier = Modifier.padding(Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.m)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (iconBitmap != null) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = iconBitmap,
                            contentDescription = null,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Spacer(Modifier.width(Spacing.m))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (secondarySubtitle != null) {
                        Text(
                            text = secondarySubtitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = buildString {
                            append(areaName)
                            if (levelName != null) append(" · $levelName")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Закрыть")
                }
            }

            // Origin badge when collected (exact source for imported marks)
            if (isCollected && origin != null) {
                val isImported = ProgressOrigins.isImport(origin)
                val badgeTint = if (isImported) ImportedBadgeColor else LuxinColors.extra.success
                val originText = if (isImported) {
                    "Из импорта: ${ProgressOrigins.label(origin)}"
                } else {
                    "Отмечено вручную"
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(badgeTint.copy(alpha = 0.14f))
                        .padding(horizontal = Spacing.m, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = if (isImported) Icons.Default.FileDownload else Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = badgeTint,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = originText,
                        style = MaterialTheme.typography.labelMedium,
                        color = badgeTint
                    )
                }
            }

            if (canSwitchToLevel && levelName != null) {
                TextButton(
                    onClick = onSwitchToLevel,
                    contentPadding = PaddingValues(horizontal = Spacing.s, vertical = 0.dp)
                ) {
                    Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Переключить на слой: $levelName", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            // Hint screenshot
            if (pictureLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(96.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                }
            } else if (pictureBitmap != null) {
                val bmp = pictureBitmap!!
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Скриншот подсказки",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(132.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onZoomPicture(bmp) }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s)
            ) {
                Button(
                    onClick = onToggleCollected,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = Spacing.touch),
                    colors = if (isCollected) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        )
                    } else {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                ) {
                    Icon(
                        imageVector = if (isCollected) Icons.Default.Close else Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(Spacing.s))
                    Text(if (isCollected) "Снять отметку" else "Собрано")
                }
                OutlinedButton(
                    onClick = onHide,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.heightIn(min = Spacing.touch)
                ) {
                    Icon(Icons.Default.VisibilityOff, contentDescription = "Скрыть", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun SpacePickerSheetContent(
    currentCode: String,
    onSelect: (KongyingMapSpace) -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.l),
        contentPadding = PaddingValues(bottom = Spacing.xxl),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        item {
            Text(
                text = "Пространство карты",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = Spacing.s)
            )
        }
        items(KongyingMapSpaces.MAIN, key = { it.code }) { sp ->
            SpaceRow(space = sp, selected = sp.code == currentCode, onClick = { onSelect(sp) })
        }
        item {
            SectionLabel("Временные области")
        }
        items(KongyingMapSpaces.EVENT, key = { it.code }) { sp ->
            SpaceRow(space = sp, selected = sp.code == currentCode, onClick = { onSelect(sp) })
        }
    }
}

@Composable
private fun SpaceRow(
    space: KongyingMapSpace,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Spacing.touch)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.m, vertical = Spacing.s),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = space.displayName,
            style = MaterialTheme.typography.bodyLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun LayerPickerSheetContent(
    layerMode: MapLayerMode,
    nearbyGroups: List<MapLayerGroup>,
    otherGroups: List<MapLayerGroup>,
    catalog: KongyingLayerCatalog,
    ruCatalog: io.github.d3tal.luxin.data.RuLocalizationCatalog,
    onSelectSurface: () -> Unit,
    onSelectAll: () -> Unit,
    onSelectLevel: (MapLayerLevel) -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.l),
        contentPadding = PaddingValues(bottom = Spacing.xxl),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        item {
            Text(
                text = "Слой карты",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = Spacing.s)
            )
            LayerOptionRow(
                label = "Поверхность",
                selected = layerMode is MapLayerMode.Surface,
                onClick = onSelectSurface
            )
            LayerOptionRow(
                label = "Все слои",
                selected = layerMode is MapLayerMode.All,
                onClick = onSelectAll
            )
        }

        if (nearbyGroups.isNotEmpty()) {
            item {
                HorizontalDivider(
                    modifier = Modifier.padding(top = Spacing.s),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SectionLabel("Рядом с центром карты")
            }
            nearbyGroups.forEachIndexed { gIdx, group ->
                item(key = "near_g_${gIdx}_${group.areaCode}_${group.id}") {
                    Text(
                        text = catalog.groupLabel(group, ruCatalog),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Spacing.s, bottom = Spacing.xs, start = Spacing.s)
                    )
                }
                itemsIndexed(group.levels, key = { lIdx, it -> "near_l_${gIdx}_${lIdx}_${it.id}" }) { _, level ->
                    LayerOptionRow(
                        label = catalog.levelLabel(group, level, ruCatalog, stripGroupPrefix = true),
                        selected = (layerMode as? MapLayerMode.Level)?.levelId == level.id,
                        onClick = { onSelectLevel(level) }
                    )
                }
            }
        }

        if (otherGroups.isNotEmpty()) {
            item {
                HorizontalDivider(
                    modifier = Modifier.padding(top = Spacing.s),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SectionLabel("Все подземные уровни")
            }
            otherGroups.forEachIndexed { gIdx, group ->
                item(key = "oth_g_${gIdx}_${group.areaCode}_${group.id}") {
                    Text(
                        text = catalog.groupLabel(group, ruCatalog),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Spacing.s, bottom = Spacing.xs, start = Spacing.s)
                    )
                }
                itemsIndexed(group.levels, key = { lIdx, it -> "oth_l_${gIdx}_${lIdx}_${it.id}" }) { _, level ->
                    LayerOptionRow(
                        label = catalog.levelLabel(group, level, ruCatalog, stripGroupPrefix = true),
                        selected = (layerMode as? MapLayerMode.Level)?.levelId == level.id,
                        onClick = { onSelectLevel(level) }
                    )
                }
            }
        }
    }
}

@Composable
private fun LayerOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Spacing.touch)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.m, vertical = Spacing.s),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MapFilterSheetContent(
    presets: List<FilterPresetSummary>,
    presetCounts: Map<Long, CountPair>,
    activeBroadFilterKeys: Set<String>,
    broadFilterIndex: BroadFilterIndex,
    broadFilterCounts: Map<String, CountPair>,
    onToggleBroadFilter: (String) -> Unit,
    onTogglePreset: (Long) -> Unit,
    onClearAllFilters: () -> Unit
) {
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Категории, 1 = Пресеты
    var expandedGroups by remember { mutableStateOf(setOf("puzzles", "seelie", "chests", "oculi", "waypoints")) }
    val activePresetCount = presets.count { it.enabled }
    val totalActive = activeBroadFilterKeys.size + activePresetCount
    val catalog = broadFilterIndex.catalog

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.l)
            .padding(bottom = Spacing.xl),
        verticalArrangement = Arrangement.spacedBy(Spacing.s)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Фильтры меток",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f)
            )
            if (totalActive > 0) {
                TextButton(onClick = onClearAllFilters) {
                    Text("Сбросить ($totalActive)")
                }
            }
        }

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                label = {
                    Text(
                        if (activeBroadFilterKeys.isNotEmpty()) "Категории (${activeBroadFilterKeys.size})"
                        else "Категории",
                        maxLines = 1
                    )
                }
            )
            SegmentedButton(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                label = {
                    Text(
                        if (activePresetCount > 0) "Пресеты ($activePresetCount)"
                        else "Пресеты",
                        maxLines = 1
                    )
                }
            )
        }

        if (selectedTab == 0) {
            Text(
                text = "Включайте широкие категории одним нажатием. Если ничего не выбрано, показаны все метки.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                for (group in catalog.sortedGroups) {
                    val groupFilters = catalog.filtersByGroup[group.key].orEmpty()
                    if (groupFilters.isEmpty()) continue
                    val expanded = group.key in expandedGroups
                    val activeInGroup = groupFilters.count {
                        broadFilterIndex.isFilterEffectiveEnabled(it.key, activeBroadFilterKeys)
                    }
                    item(key = "grp_${group.key}") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = Spacing.xs)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .clickable {
                                    expandedGroups = if (expanded) expandedGroups - group.key
                                    else expandedGroups + group.key
                                }
                                .padding(horizontal = Spacing.m, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = group.titleRu,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (activeInGroup > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (activeInGroup > 0) {
                                Text(
                                    text = "выбрано: $activeInGroup",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(Spacing.s))
                            }
                            Icon(
                                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    if (expanded) {
                        items(groupFilters, key = { "flt_${it.key}" }) { filter ->
                            val isChild = groupFilters.any { filter.key in it.children }
                            val enabled = broadFilterIndex.isFilterEffectiveEnabled(filter.key, activeBroadFilterKeys)
                            val counts = broadFilterCounts[filter.key]
                            val iconBitmap = remember(filter.iconKey) {
                                MapIconRepository.getBitmapForKey(context, filter.iconKey)?.asImageBitmap()
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = if (isChild) 18.dp else 0.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (enabled) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                        else Color.Transparent
                                    )
                                    .clickable { onToggleBroadFilter(filter.key) }
                                    .padding(horizontal = Spacing.s, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = enabled,
                                    onCheckedChange = { onToggleBroadFilter(filter.key) }
                                )
                                if (iconBitmap != null) {
                                    Image(
                                        bitmap = iconBitmap,
                                        contentDescription = null,
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Spacer(Modifier.width(Spacing.s))
                                }
                                Text(
                                    text = filter.titleRu,
                                    style = if (filter.isBroad) MaterialTheme.typography.titleSmall
                                    else MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (counts != null && counts.total > 0) {
                                    Spacer(Modifier.width(Spacing.s))
                                    Text(
                                        text = "${counts.collected}/${counts.total}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            if (presets.isEmpty()) {
                Text(
                    text = "Пресеты ещё не созданы — создайте их на вкладке «Пресеты».",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = "Пресеты позволяют быстро включать сохранённые наборы категорий и предметов.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    items(presets, key = { it.id }) { preset ->
                        val counts = presetCounts[preset.id]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = Spacing.touch)
                                .clickable { onTogglePreset(preset.id) }
                                .padding(vertical = Spacing.xs),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(preset.name, style = MaterialTheme.typography.bodyLarge)
                                val sub = buildString {
                                    if (counts != null && counts.total > 0) {
                                        append("${counts.collected} / ${counts.total}")
                                    }
                                    val parts = buildList {
                                        if (preset.filterKeys.isNotEmpty()) add("категорий: ${preset.filterKeys.size}")
                                        if (preset.itemIds.isNotEmpty()) add("предметов: ${preset.itemIds.size}")
                                    }
                                    if (parts.isNotEmpty()) {
                                        if (isNotEmpty()) append(" · ")
                                        append(parts.joinToString(", "))
                                    }
                                }
                                if (sub.isNotEmpty()) {
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Switch(
                                checked = preset.enabled,
                                onCheckedChange = { onTogglePreset(preset.id) }
                            )
                        }
                    }
                }
            }
        }
    }
}
