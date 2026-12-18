package io.github.d3tal.luxin.ui.presets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.d3tal.luxin.data.KongyingCatalogStore
import io.github.d3tal.luxin.data.KongyingMarkerStore
import io.github.d3tal.luxin.data.LocalizedNameResolver
import io.github.d3tal.luxin.data.MarkerPictureLoader
import io.github.d3tal.luxin.data.MarkerPicturePlanner
import io.github.d3tal.luxin.data.MarkerPictureSyncManager
import io.github.d3tal.luxin.data.PictureRegionOption
import io.github.d3tal.luxin.data.PictureSyncPlan
import io.github.d3tal.luxin.data.PictureSyncScopeMode
import io.github.d3tal.luxin.ui.components.CardShape
import io.github.d3tal.luxin.ui.components.GoldProgressBar
import io.github.d3tal.luxin.ui.theme.LuxinColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * In-app manager for selective on-device downloading of Kongying marker hint screenshots
 * (by active presets or by chosen regions, compressed locally to 640px WebP, no external server).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MarkerPicturesSyncCard() {
    val context = LocalContext.current
    val dataSnapshot by OverlayDataRepositoryState()
    val allMarkers by KongyingMarkerStore.allMarkers.collectAsStateWithLifecycle()
    val catalogAreas by KongyingCatalogStore.areas.collectAsStateWithLifecycle()
    val syncState by MarkerPictureSyncManager.state.collectAsStateWithLifecycle()
    val cacheStats by MarkerPictureSyncManager.cacheStats.collectAsStateWithLifecycle()

    var mode by remember { mutableStateOf(PictureSyncScopeMode.ACTIVE_PRESETS) }
    var skipCollected by remember { mutableStateOf(true) }
    var intersectActivePresetsInRegions by remember { mutableStateOf(false) }
    var selectedRegionIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    var regionOptions by remember { mutableStateOf<List<PictureRegionOption>>(emptyList()) }
    var plan by remember { mutableStateOf(PictureSyncPlan(0, emptyList(), 0)) }
    var isPlanning by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        MarkerPictureSyncManager.refreshCacheStats(context)
    }

    // Recompute region options off the Main thread whenever markers/areas/filters change.
    LaunchedEffect(
        allMarkers,
        catalogAreas,
        dataSnapshot.version,
        dataSnapshot.manualLocalizedNames,
        skipCollected,
        intersectActivePresetsInRegions
    ) {
        if (allMarkers.isEmpty()) {
            regionOptions = emptyList()
            return@LaunchedEffect
        }
        val ruCatalog = LocalizedNameResolver.ruCatalog(context)
        val allowedForRegions = if (intersectActivePresetsInRegions) dataSnapshot.activeAllowedItemIds else null
        regionOptions = withContext(Dispatchers.Default) {
            MarkerPicturePlanner.buildRegionOptions(
                areas = catalogAreas,
                markers = allMarkers,
                manualOverrides = dataSnapshot.manualLocalizedNames,
                ruCatalog = ruCatalog,
                collectedIds = dataSnapshot.collectedMarkerIds,
                hiddenIds = dataSnapshot.hiddenMarkerIds,
                skipCollected = skipCollected,
                allowedItemIds = allowedForRegions
            )
        }
    }

    // Recompute download plan (including on-disk cached check) on Dispatchers.IO.
    LaunchedEffect(
        allMarkers,
        mode,
        selectedRegionIds,
        regionOptions,
        dataSnapshot.version,
        skipCollected,
        intersectActivePresetsInRegions,
        cacheStats
    ) {
        if (allMarkers.isEmpty()) {
            plan = PictureSyncPlan(0, emptyList(), 0)
            return@LaunchedEffect
        }
        isPlanning = true
        val selectedAreas = if (mode == PictureSyncScopeMode.REGIONS) {
            regionOptions
                .filter { it.regionId in selectedRegionIds }
                .flatMapTo(HashSet()) { it.childAreaIds }
        } else {
            emptySet()
        }
        val allowedItemIds = when (mode) {
            PictureSyncScopeMode.ACTIVE_PRESETS -> dataSnapshot.activeAllowedItemIds
            PictureSyncScopeMode.REGIONS -> if (intersectActivePresetsInRegions) dataSnapshot.activeAllowedItemIds else null
        }
        val computed = withContext(Dispatchers.IO) {
            MarkerPicturePlanner.planDownload(
                markers = allMarkers,
                mode = mode,
                selectedAreaIds = selectedAreas,
                allowedItemIds = allowedItemIds,
                collectedIds = dataSnapshot.collectedMarkerIds,
                hiddenIds = dataSnapshot.hiddenMarkerIds,
                skipCollected = skipCollected,
                isCached = { url -> MarkerPictureLoader.isCachedOnDisk(context, url) }
            )
        }
        plan = computed
        isPlanning = false
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        border = BorderStroke(1.dp, LuxinColors.extra.goldBorder.copy(alpha = 0.18f)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.PhotoLibrary,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Офлайн-скриншоты подсказок",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (cacheStats.fileCount > 0) {
                    TextButton(
                        onClick = { MarkerPictureSyncManager.clearCache(context) },
                        enabled = !syncState.running
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Очистить")
                    }
                }
            }

            Text(
                text = "В кэше на устройстве: ${cacheStats.fileCount} шт. (${MarkerPictureSyncManager.formatBytes(cacheStats.totalBytes)}) · WebP 640px",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
            )

            if (allMarkers.isEmpty()) {
                Text(
                    text = "Сначала синхронизируйте базу Kongying — после этого можно скачать скриншоты по пресетам или регионам.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = mode == PictureSyncScopeMode.ACTIVE_PRESETS,
                        onClick = { mode = PictureSyncScopeMode.ACTIVE_PRESETS },
                        enabled = !syncState.running,
                        label = { Text("По активным пресетам") }
                    )
                    FilterChip(
                        selected = mode == PictureSyncScopeMode.REGIONS,
                        onClick = { mode = PictureSyncScopeMode.REGIONS },
                        enabled = !syncState.running,
                        label = { Text("По регионам") }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = skipCollected,
                        onCheckedChange = { skipCollected = it },
                        enabled = !syncState.running
                    )
                    Text(
                        text = "Пропускать уже собранные метки",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (mode == PictureSyncScopeMode.REGIONS && dataSnapshot.activePresets.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = intersectActivePresetsInRegions,
                            onCheckedChange = { intersectActivePresetsInRegions = it },
                            enabled = !syncState.running
                        )
                        Text(
                            text = "Только из активных пресетов (${dataSnapshot.activePresets.size})",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                if (mode == PictureSyncScopeMode.ACTIVE_PRESETS) {
                    if (dataSnapshot.activePresets.isEmpty()) {
                        Text(
                            text = "Включите хотя бы один пресет фильтров выше (или в оверлее), чтобы выбрать категории для скачивания.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                        )
                    } else {
                        val names = dataSnapshot.activePresets.joinToString(", ") { it.name }
                        Text(
                            text = "Активные пресеты: $names",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
                        )
                    }
                } else {
                    if (regionOptions.isEmpty()) {
                        Text(
                            text = "Нет регионов со скриншотами под текущие условия.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                        )
                    } else {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            for (region in regionOptions) {
                                val selected = region.regionId in selectedRegionIds
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        selectedRegionIds = if (selected) {
                                            selectedRegionIds - region.regionId
                                        } else {
                                            selectedRegionIds + region.regionId
                                        }
                                    },
                                    enabled = !syncState.running,
                                    label = { Text("${region.displayName} (${region.pictureCount})") }
                                )
                            }
                        }
                    }
                }

                val planSummary = when {
                    isPlanning -> "Подсчёт скриншотов…"
                    plan.totalUniqueUrls == 0 -> "Под выбранные условия скриншотов нет"
                    plan.toDownloadCount == 0 -> "Все ${plan.totalUniqueUrls} скриншотов уже в офлайн-кэше"
                    else -> "К загрузке: ${plan.toDownloadCount} шт. (~${MarkerPictureSyncManager.formatBytes(plan.estimatedBytes)})" +
                        if (plan.alreadyCachedCount > 0) " · уже в кэше: ${plan.alreadyCachedCount}" else ""
                }
                Text(
                    text = planSummary,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary
                )

                if (syncState.running) {
                    GoldProgressBar(
                        fraction = syncState.progressFraction,
                        height = 6
                    )
                    val retryStatus = syncState.statusText
                    if (syncState.retryPass > 0 && !retryStatus.isNullOrBlank()) {
                        Text(
                            text = retryStatus,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(
                        text = "${syncState.processed} / ${syncState.total} · " +
                            "скачано: ${syncState.downloaded} (${MarkerPictureSyncManager.formatBytes(syncState.bytesAdded)})" +
                            if (syncState.failed > 0) " · ошибок: ${syncState.failed}" else "",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "Загрузка идёт в фоне (6 потоков) — приложение можно свернуть, прогресс в шторке уведомлений.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                    OutlinedButton(
                        onClick = { MarkerPictureSyncManager.cancelSync() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Остановить (прогресс сохранится)")
                    }
                } else {
                    val scopeLabel = if (mode == PictureSyncScopeMode.ACTIVE_PRESETS) {
                        dataSnapshot.activePresets.joinToString(" + ") { it.name }.ifBlank { "Пресеты" }
                    } else {
                        regionOptions.filter { it.regionId in selectedRegionIds }
                            .joinToString(", ") { it.displayName }
                            .ifBlank { "Регионы" }
                    }
                    Button(
                        onClick = {
                            MarkerPictureSyncManager.startSync(
                                context = context,
                                scopeLabel = scopeLabel,
                                urls = plan.urls
                            )
                        },
                        enabled = !isPlanning && plan.toDownloadCount > 0,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Скачать подсказки (${plan.toDownloadCount})")
                    }
                }

                syncState.statusText?.takeIf { !syncState.running }?.let { status ->
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
                    )
                }
                syncState.errorText?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun OverlayDataRepositoryState() =
    io.github.d3tal.luxin.data.OverlayDataRepository.snapshot.collectAsStateWithLifecycle()
