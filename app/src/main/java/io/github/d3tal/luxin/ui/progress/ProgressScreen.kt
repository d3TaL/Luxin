package io.github.d3tal.luxin.ui.progress

import android.app.Activity
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.d3tal.luxin.data.BackupZipCodec
import io.github.d3tal.luxin.data.FilterPresetSummary
import io.github.d3tal.luxin.data.ImportMode
import io.github.d3tal.luxin.data.KongyingMarkerStore
import io.github.d3tal.luxin.data.LuxinModuleBridge
import io.github.d3tal.luxin.data.LuxinModuleInfo
import io.github.d3tal.luxin.data.MapIconRepository
import io.github.d3tal.luxin.data.OverlayDataRepository
import io.github.d3tal.luxin.data.db.ProgressOrigins
import io.github.d3tal.luxin.data.filters.BroadFilterCatalog
import io.github.d3tal.luxin.data.wish.WishDataSnapshot
import io.github.d3tal.luxin.data.wish.WishSyncUiState
import io.github.d3tal.luxin.ui.components.CountText
import io.github.d3tal.luxin.ui.components.EmptyState
import io.github.d3tal.luxin.ui.components.GoldProgressBar
import io.github.d3tal.luxin.ui.components.IconBadge
import io.github.d3tal.luxin.ui.components.LuxinCard
import io.github.d3tal.luxin.ui.components.NavRow
import io.github.d3tal.luxin.ui.components.ProgressLine
import io.github.d3tal.luxin.ui.components.ScreenHeader
import io.github.d3tal.luxin.ui.components.SectionLabel
import io.github.d3tal.luxin.ui.theme.LuxinColors
import io.github.d3tal.luxin.ui.theme.Spacing
import io.github.d3tal.luxin.ui.wishes.WishCounterContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ProgressSubTab(val label: String) {
    MAP("Карта"),
    WISHES("Молитвы")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProgressScreen(
    selectedSubTab: ProgressSubTab,
    onSelectSubTab: (ProgressSubTab) -> Unit,
    progress: AppProgressSummary,
    broadCatalog: BroadFilterCatalog,
    activePresets: List<FilterPresetSummary>,
    hiddenCount: Int,
    hasMarkersLoaded: Boolean,
    appsampleModule: LuxinModuleInfo?,
    wishSnapshot: WishDataSnapshot,
    wishSyncState: WishSyncUiState,
    wishModule: LuxinModuleInfo?,
    darkTheme: Boolean,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var expandedRegionIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var showAllCategories by remember { mutableStateOf(false) }
    var importMode by remember { mutableStateOf(ImportMode.MERGE) }
    var isImporting by remember { mutableStateOf(false) }
    var isExporting by remember { mutableStateOf(false) }
    var importReportText by remember { mutableStateOf<String?>(null) }
    var importErrorText by remember { mutableStateOf<String?>(null) }
    var confirmClearHidden by remember { mutableStateOf(false) }

    val exportZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        isExporting = true
        scope.launch {
            try {
                runCatching {
                    val json = OverlayDataRepository.exportLuxinBackupJson(context)
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            BackupZipCodec.writeZip(json, out)
                        } ?: error("Не удалось открыть файл для записи")
                    }
                }.onSuccess {
                    Toast.makeText(context, "Бэкап Luxin ZIP сохранён", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    importErrorText = "Ошибка экспорта: ${err.message}"
                }
            } finally {
                isExporting = false
            }
        }
    }

    fun runImportFromUri(uri: Uri, toastOnSuccess: String? = null) {
        importErrorText = null
        importReportText = null
        isImporting = true
        scope.launch {
            try {
                runCatching {
                    val rawJson = withContext(Dispatchers.IO) {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: error("Не удалось прочитать файл")
                        BackupZipCodec.decodeImportBytes(bytes)
                    }
                    val knownIds = KongyingMarkerStore.allMarkers.value.mapTo(HashSet()) { it.id }
                    OverlayDataRepository.importProgressJson(
                        context = context,
                        rawJson = rawJson,
                        mode = importMode,
                        knownMarkerIds = knownIds
                    )
                }.onSuccess { report ->
                    importReportText = report.toSummaryText()
                    if (toastOnSuccess != null) {
                        Toast.makeText(context, toastOnSuccess, Toast.LENGTH_SHORT).show()
                    }
                }.onFailure { err ->
                    importErrorText = "Ошибка импорта: ${err.message}"
                }
            } finally {
                isImporting = false
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) runImportFromUri(uri)
    }

    val appsampleModuleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = LuxinModuleBridge.extractResultUri(result.data)
        if (uri == null) {
            importErrorText = "Модуль AppSample не вернул файл данных"
            return@rememberLauncherForActivityResult
        }
        runImportFromUri(uri, toastOnSuccess = "Импорт из AppSample завершён")
    }

    val importMimeTypes = remember {
        arrayOf("application/zip", "application/json", "text/plain", "application/octet-stream", "*/*")
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = Spacing.l)
    ) {
        ScreenHeader(
            title = "Прогресс",
            subtitle = if (selectedSubTab == ProgressSubTab.MAP) {
                "Сводка по меткам, регионам и бэкап"
            } else {
                "Счётчик молитв, гарант и Paimon.moe"
            }
        )

        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.m)
        ) {
            ProgressSubTab.entries.forEachIndexed { idx, sub ->
                SegmentedButton(
                    selected = selectedSubTab == sub,
                    onClick = { onSelectSubTab(sub) },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = ProgressSubTab.entries.size),
                    label = { Text(sub.label, maxLines = 1) }
                )
            }
        }

        if (selectedSubTab == ProgressSubTab.WISHES) {
            WishCounterContent(
                wishSnapshot = wishSnapshot,
                syncState = wishSyncState,
                wishModule = wishModule,
                darkTheme = darkTheme,
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = Spacing.xxl),
                verticalArrangement = Arrangement.spacedBy(Spacing.m)
            ) {

        // Top summary card
        item(key = "summary") {
            LuxinCard {
                val pct = if (progress.totalMarkers > 0) {
                    progress.totalCollected * 100f / progress.totalMarkers
                } else 0f

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = "Всего собрано",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                        ) {
                            Text(
                                text = "${progress.totalCollected}",
                                style = MaterialTheme.typography.displaySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (progress.totalMarkers > 0) {
                                Text(
                                    text = "/ ${progress.totalMarkers}",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 3.dp)
                                )
                            }
                        }
                    }
                    if (progress.totalMarkers > 0) {
                        Text(
                            text = "${"%.1f".format(pct)}%",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                if (progress.totalMarkers > 0) {
                    GoldProgressBar(progress.totalCollected.toFloat() / progress.totalMarkers)
                }

                if (progress.importedCount > 0) {
                    val details = progress.importOriginBreakdown.joinToString(", ") { (origin, count) ->
                        "${ProgressOrigins.label(origin)}: $count"
                    }
                    Text(
                        text = if (details.isNotEmpty()) {
                            "Из импорта: ${progress.importedCount} ($details)"
                        } else {
                            "Из импорта: ${progress.importedCount}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (activePresets.isNotEmpty() && progress.totalMarkers > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        text = "Активные пресеты",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                        for (preset in activePresets) {
                            val counts = progress.presetCounts[preset.id] ?: CountPair()
                            ProgressLine(
                                title = preset.name,
                                collected = counts.collected,
                                total = counts.total
                            )
                        }
                    }
                }
            }
        }

        // Broad categories breakdown
        if (hasMarkersLoaded && progress.isReady && progress.broadFilterCounts.isNotEmpty()) {
            item(key = "categories_label") {
                SectionLabel("Основные категории")
            }
            item(key = "categories_card") {
                val primaryKeys = listOf(
                    "oculi_all",
                    "chests_all",
                    "puzzles_all",
                    "time_trial",
                    "seelie_all",
                    "shrine_of_depths",
                    "waypoints_all"
                )
                val extraKeys = listOf(
                    "anemoculus", "geoculus", "electroculus", "dendroculus",
                    "hydroculus", "pyroculus", "lunoculus", "cryoculus",
                    "seelie", "seelie_court", "electro_seelie", "warming_seelie",
                    "monetoo", "frost_sprite", "hydro_eidolon",
                    "buried", "combat_chest", "crimson_agate", "lumenspar", "spirit_carp"
                )
                val visibleKeys = if (showAllCategories) primaryKeys + extraKeys else primaryKeys
                LuxinCard {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                        for (key in visibleKeys) {
                            val def = broadCatalog.filtersByKey[key] ?: continue
                            val counts = progress.broadFilterCounts[key] ?: continue
                            if (counts.total <= 0) continue
                            val iconBitmap = remember(def.iconKey) {
                                MapIconRepository.getBitmapForKey(context, def.iconKey)?.asImageBitmap()
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.m)
                            ) {
                                if (iconBitmap != null) {
                                    Image(
                                        bitmap = iconBitmap,
                                        contentDescription = null,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                                ProgressLine(
                                    title = def.titleRu,
                                    collected = counts.collected,
                                    total = counts.total,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        TextButton(
                            onClick = { showAllCategories = !showAllCategories },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text(if (showAllCategories) "Свернуть детали" else "Показать по типам окулусов и фей")
                        }
                    }
                }
            }
        }

        // Regions breakdown
        item(key = "regions_label") {
            SectionLabel("Регионы")
        }

        if (!hasMarkersLoaded) {
            item(key = "regions_empty") {
                LuxinCard {
                    EmptyState(
                        icon = Icons.Default.BarChart,
                        title = "База меток не загружена",
                        message = "Синхронизируйте базу Kongying в настройках, чтобы видеть прогресс по регионам и категориям."
                    ) {
                        OutlinedButton(onClick = onOpenSettings, shape = RoundedCornerShape(12.dp)) {
                            Text("Открыть настройки")
                        }
                    }
                }
            }
        } else if (!progress.isReady) {
            item(key = "regions_loading") {
                LuxinCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.m)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Подсчёт прогресса…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        } else {
            items(progress.regions, key = { "region_${it.regionId}" }) { region ->
                val expanded = region.regionId in expandedRegionIds
                RegionProgressCard(
                    region = region,
                    expanded = expanded,
                    onToggle = {
                        expandedRegionIds = if (expanded) {
                            expandedRegionIds - region.regionId
                        } else {
                            expandedRegionIds + region.regionId
                        }
                    }
                )
            }
        }

        // Backup & Import section
        item(key = "backup_label") {
            SectionLabel("Бэкап и импорт")
        }

        item(key = "backup_card") {
            LuxinCard {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text(
                        text = "Режим импорта",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = importMode == ImportMode.MERGE,
                            onClick = { importMode = ImportMode.MERGE },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                            label = { Text("Слияние") }
                        )
                        SegmentedButton(
                            selected = importMode == ImportMode.REPLACE,
                            onClick = { importMode = ImportMode.REPLACE },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                            label = { Text("Замена") }
                        )
                    }
                    if (importMode == ImportMode.REPLACE) {
                        Text(
                            text = "Внимание: режим замены перезапишет текущий прогресс выбранным файлом.",
                            style = MaterialTheme.typography.bodySmall,
                            color = LuxinColors.extra.warning
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                ) {
                    OutlinedButton(
                        onClick = { exportZipLauncher.launch("luxin-backup.zip") },
                        enabled = !isExporting && !isImporting,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = Spacing.touch)
                    ) {
                        Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text(if (isExporting) "Сохранение…" else "Экспорт ZIP", maxLines = 1)
                    }
                    Button(
                        onClick = { importLauncher.launch(importMimeTypes) },
                        enabled = !isImporting && !isExporting,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = Spacing.touch)
                    ) {
                        Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text(if (isImporting) "Импорт…" else "Импорт ZIP", maxLines = 1)
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Text(
                    text = "Сторонние сервисы",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                NavRow(
                    title = "Импорт из Kongying",
                    description = "Импорт сохранённого архива (JSON)",
                    icon = Icons.Default.CloudDownload,
                    onClick = { if (!isImporting) importLauncher.launch(importMimeTypes) }
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                val directAppsampleModule = appsampleModule?.takeIf { it.supportsDirectImport }
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconBadge(Icons.Default.Map, size = 36)
                        Spacer(Modifier.width(Spacing.m))
                        Column(Modifier.weight(1f)) {
                            Text("Импорт из AppSample", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = when {
                                    !hasMarkersLoaded -> "Сначала загрузите базу меток в настройках"
                                    directAppsampleModule != null -> "Выберите JSON-файл или откройте модуль"
                                    else -> "Выберите JSON-файл или установите модуль AppSample"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (!hasMarkersLoaded) {
                                    Toast.makeText(context, "Сначала синхронизируйте базу Kongying в настройках", Toast.LENGTH_SHORT).show()
                                } else if (!isImporting) {
                                    importLauncher.launch(importMimeTypes)
                                }
                            },
                            enabled = !isImporting && !isExporting,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = Spacing.touch)
                        ) {
                            Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(Spacing.xs))
                            Text("JSON-файл", maxLines = 1)
                        }

                        if (directAppsampleModule != null) {
                            Button(
                                onClick = {
                                    if (!hasMarkersLoaded) {
                                        Toast.makeText(context, "Сначала синхронизируйте базу Kongying в настройках", Toast.LENGTH_SHORT).show()
                                    } else if (!isImporting) {
                                        runCatching {
                                            val launchIntent = LuxinModuleBridge.createAppsampleImportIntent(
                                                module = directAppsampleModule,
                                                darkTheme = darkTheme,
                                                importMode = importMode
                                            )
                                            appsampleModuleLauncher.launch(launchIntent)
                                        }.onFailure { err ->
                                            importErrorText = "Не удалось открыть модуль AppSample: ${err.message}"
                                        }
                                    }
                                },
                                enabled = !isImporting && !isExporting,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = Spacing.touch)
                            ) {
                                Icon(Icons.Default.Extension, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(Spacing.xs))
                                Text("Модуль", maxLines = 1)
                            }
                        } else {
                            OutlinedButton(
                                onClick = {
                                    val msg = if (appsampleModule != null) {
                                        "Установлена устаревшая версия модуля AppSample — обновите модуль"
                                    } else {
                                        "Модуль AppSample не установлен"
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = Spacing.touch)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Extension,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(Spacing.xs))
                                Text(
                                    text = "Модуль",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                importReportText?.let { report ->
                    Surface(
                        color = LuxinColors.extra.goldSubtleFill,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = report,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(Spacing.m)
                        )
                    }
                }
                importErrorText?.let { err ->
                    Surface(
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(Spacing.m)
                        )
                    }
                }

                if (hiddenCount > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    OutlinedButton(
                        onClick = { confirmClearHidden = true },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = Spacing.touch)
                    ) {
                        Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Spacing.s))
                        Text("Вернуть скрытые метки ($hiddenCount)")
                    }
                }
            }
        }
            }
        }
    }

    if (confirmClearHidden) {
        AlertDialog(
            onDismissRequest = { confirmClearHidden = false },
            title = { Text("Вернуть скрытые метки?") },
            text = { Text("Все $hiddenCount скрытых меток снова появятся на карте и в подсчёте прогресса.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClearHidden = false
                        scope.launch {
                            OverlayDataRepository.clearAllHiddenMarkers(context)
                            Toast.makeText(context, "Скрытые метки возвращены на карту", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Text("Вернуть")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHidden = false }) { Text("Отмена") }
            }
        )
    }
}

@Composable
private fun RegionProgressCard(
    region: RegionProgressRow,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val context = LocalContext.current
    LuxinCard(contentPadding = 12) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onToggle)
                .padding(Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(Spacing.s)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = region.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                CountText(region.collected, region.total)
                Spacer(Modifier.width(Spacing.xs))
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Свернуть" else "Раскрыть",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            GoldProgressBar(if (region.total > 0) region.collected.toFloat() / region.total else 0f)
        }

        if (expanded && region.items.isNotEmpty()) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = Spacing.xs),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            Column(
                modifier = Modifier.padding(horizontal = Spacing.xs),
                verticalArrangement = Arrangement.spacedBy(Spacing.s)
            ) {
                for (item in region.items) {
                    val iconBitmap = remember(item.iconId) {
                        MapIconRepository.getBitmapForIconId(context, item.iconId)?.asImageBitmap()
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (iconBitmap != null) {
                            Image(
                                bitmap = iconBitmap,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(Spacing.s))
                        }
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(Spacing.s))
                        Text(
                            text = "${item.collected} / ${item.total}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (item.collected >= item.total && item.total > 0) {
                                LuxinColors.extra.success
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
            Spacer(Modifier.height(Spacing.xs))
        }
    }
}
