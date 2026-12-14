package io.github.d3tal.luxin.ui.presets

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.d3tal.luxin.data.FilterPresetSummary
import io.github.d3tal.luxin.data.ImportMode
import io.github.d3tal.luxin.data.KongyingCatalogStore
import io.github.d3tal.luxin.data.KongyingItem
import io.github.d3tal.luxin.data.KongyingMarkerStore
import io.github.d3tal.luxin.data.LocalizedNameResolver
import io.github.d3tal.luxin.data.MapIconRepository
import io.github.d3tal.luxin.data.OverlayDataRepository
import io.github.d3tal.luxin.data.db.LocalizedEntityTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Minimal in-app manager for Room filter presets (keyed by Kongying itemId with localized names),
 * progress backup export, and Luxin/Kongying partial progress import.
 */
@Composable
fun PresetEditorCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dataSnapshot by OverlayDataRepository.snapshot.collectAsStateWithLifecycle()
    val catalogItems by KongyingCatalogStore.items.collectAsStateWithLifecycle()
    val catalogAreas by KongyingCatalogStore.areas.collectAsStateWithLifecycle()

    var editingPreset by remember { mutableStateOf<FilterPresetSummary?>(null) }
    var creatingNewPreset by remember { mutableStateOf(false) }
    var importMode by remember { mutableStateOf(ImportMode.MERGE) }
    var isImporting by remember { mutableStateOf(false) }
    var importReportText by remember { mutableStateOf<String?>(null) }
    var importErrorText by remember { mutableStateOf<String?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val json = OverlayDataRepository.exportLuxinBackupJson(context)
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("Не удалось открыть файл для записи")
                }
            }.onSuccess {
                Toast.makeText(context, "Бэкап Luxin сохранён", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, "Ошибка экспорта: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importErrorText = null
        importReportText = null
        isImporting = true
        scope.launch {
            try {
                runCatching {
                    val raw = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                            ?: error("Не удалось прочитать файл")
                    }
                    val knownIds = KongyingMarkerStore.allMarkers.value.mapTo(HashSet()) { it.id }
                    OverlayDataRepository.importProgressJson(
                        context = context,
                        rawJson = raw,
                        mode = importMode,
                        knownMarkerIds = knownIds
                    )
                }.onSuccess { report ->
                    importReportText = report.toSummaryText()
                }.onFailure { err ->
                    importErrorText = "Ошибка импорта: ${err.message}"
                }
            } finally {
                isImporting = false
            }
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.FilterList,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Пресеты фильтров и прогресс (Room)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                text = "Собрано: ${dataSnapshot.collectedMarkerIds.size} · " +
                    "Скрыто: ${dataSnapshot.hiddenMarkerIds.size} · " +
                    "Пресеты: ${dataSnapshot.presets.size} (активно: ${dataSnapshot.activePresets.size})",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
            )
            if (dataSnapshot.hiddenMarkerIds.isNotEmpty()) {
                TextButton(
                    onClick = {
                        scope.launch {
                            OverlayDataRepository.clearAllHiddenMarkers(context)
                            Toast.makeText(context, "Скрытые метки возвращены на карту", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("Вернуть скрытые метки (${dataSnapshot.hiddenMarkerIds.size})")
                }
            }

            if (dataSnapshot.presets.isEmpty()) {
                Text(
                    text = "Пресеты появятся автоматически после синхронизации Kongying, либо создайте свой набор вручную.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (preset in dataSnapshot.presets) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Switch(
                                checked = preset.enabled,
                                onCheckedChange = {
                                    scope.launch { OverlayDataRepository.togglePresetEnabled(context, preset.id) }
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = preset.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Предметов Kongying: ${preset.itemIds.size}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                                )
                            }
                            IconButton(onClick = { editingPreset = preset }) {
                                Icon(Icons.Default.Edit, contentDescription = "Редактировать")
                            }
                            IconButton(onClick = {
                                scope.launch { OverlayDataRepository.deletePreset(context, preset.id) }
                            }) {
                                Icon(Icons.Default.Delete, contentDescription = "Удалить")
                            }
                        }
                    }
                }
            }

            Button(
                onClick = { creatingNewPreset = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Создать пресет")
            }

            HorizontalDivider()

            Text(
                text = "Бэкап Luxin и импорт прогресса (Kongying / AppSample)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = importMode == ImportMode.MERGE,
                    onClick = { importMode = ImportMode.MERGE },
                    label = { Text("Слияние") }
                )
                FilterChip(
                    selected = importMode == ImportMode.REPLACE,
                    onClick = { importMode = ImportMode.REPLACE },
                    label = { Text("Замена") }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { exportLauncher.launch("luxin-backup.json") },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Экспорт JSON")
                }
                Button(
                    onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                    enabled = !isImporting,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (isImporting) "Импорт..." else "Импорт JSON")
                }
            }

            importReportText?.let { report ->
                Text(
                    text = report,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            importErrorText?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }

    if (creatingNewPreset) {
        PresetEditDialog(
            initialName = "",
            initialItemIds = emptySet(),
            allItems = catalogItems,
            areaNamesById = remember(catalogAreas, dataSnapshot.manualLocalizedNames) {
                val ru = LocalizedNameResolver.ruCatalog(context)
                catalogAreas.associate { a ->
                    a.id to LocalizedNameResolver.resolveAreaName(a, dataSnapshot.manualLocalizedNames, ru)
                }
            },
            manualOverrides = dataSnapshot.manualLocalizedNames,
            onDismiss = { creatingNewPreset = false },
            onSave = { name, ids ->
                scope.launch {
                    OverlayDataRepository.createPreset(context, name, ids)
                    creatingNewPreset = false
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
    }

    editingPreset?.let { preset ->
        PresetEditDialog(
            initialName = preset.name,
            initialItemIds = preset.itemIds,
            allItems = catalogItems,
            areaNamesById = remember(catalogAreas, dataSnapshot.manualLocalizedNames) {
                val ru = LocalizedNameResolver.ruCatalog(context)
                catalogAreas.associate { a ->
                    a.id to LocalizedNameResolver.resolveAreaName(a, dataSnapshot.manualLocalizedNames, ru)
                }
            },
            manualOverrides = dataSnapshot.manualLocalizedNames,
            onDismiss = { editingPreset = null },
            onSave = { name, ids ->
                scope.launch {
                    OverlayDataRepository.updatePreset(context, preset.id, name, ids)
                    editingPreset = null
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
    }
}

private data class DisplayCatalogItem(
    val item: KongyingItem,
    val localizedName: String,
    val areaName: String,
    val searchKey: String
)

@Composable
private fun PresetEditDialog(
    initialName: String,
    initialItemIds: Set<Long>,
    allItems: List<KongyingItem>,
    areaNamesById: Map<Long, String>,
    manualOverrides: Map<Pair<String, Long>, String>,
    onDismiss: () -> Unit,
    onSave: (name: String, itemIds: Set<Long>) -> Unit,
    onRenameItem: (itemId: Long, newName: String) -> Unit
) {
    val context = LocalContext.current
    val ruCatalog = remember { LocalizedNameResolver.ruCatalog(context) }
    val iconCatalog = remember { MapIconRepository.catalog(context) }

    var presetName by remember(initialName) { mutableStateOf(initialName) }
    var selectedIds by remember(initialItemIds) { mutableStateOf(initialItemIds) }
    var query by remember { mutableStateOf("") }
    var onlySelected by remember { mutableStateOf(false) }
    var renamingItem by remember { mutableStateOf<DisplayCatalogItem?>(null) }

    val displayItems = remember(allItems, areaNamesById, manualOverrides) {
        allItems.map { item ->
            val locName = LocalizedNameResolver.resolveItemName(item, manualOverrides, ruCatalog, iconCatalog)
            val areaName = areaNamesById[item.areaId] ?: "Область #${item.areaId}"
            val enHint = iconCatalog.nameForIconId(item.iconId).orEmpty()
            DisplayCatalogItem(
                item = item,
                localizedName = locName,
                areaName = areaName,
                searchKey = "$locName $enHint ${item.name} $areaName ${item.id}".lowercase()
            )
        }.sortedWith(compareBy<DisplayCatalogItem> { it.localizedName.lowercase() }.thenBy { it.areaName })
    }

    val filteredItems = remember(displayItems, query, onlySelected, selectedIds) {
        val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        displayItems.filter { entry ->
            if (onlySelected && entry.item.id !in selectedIds) return@filter false
            tokens.all { tok -> tok in entry.searchKey }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.88f),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = if (initialName.isBlank()) "Новый пресет" else "Редактор пресета",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )

                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("Название пресета") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Поиск (RU / EN / ZH / ID Kongying)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = onlySelected,
                        onClick = { onlySelected = !onlySelected },
                        label = { Text("Выбрано: ${selectedIds.size}") }
                    )
                    if (filteredItems.isNotEmpty() && query.isNotBlank()) {
                        TextButton(onClick = {
                            selectedIds = selectedIds + filteredItems.map { it.item.id }
                        }) {
                            Text("+ Все (${filteredItems.size})")
                        }
                        TextButton(onClick = {
                            selectedIds = selectedIds - filteredItems.mapTo(HashSet()) { it.item.id }
                        }) {
                            Text("− Снять")
                        }
                    }
                }

                if (allItems.isEmpty()) {
                    Text(
                        text = "Список предметов Kongying пуст. Нажмите «Синхронизировать базу Kongying» на главном экране.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        items(filteredItems, key = { it.item.id }) { entry ->
                            val checked = entry.item.id in selectedIds
                            val iconBitmap = remember(entry.item.iconId) {
                                MapIconRepository.getBitmapForIconId(context, entry.item.iconId)?.asImageBitmap()
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedIds = if (checked) selectedIds - entry.item.id
                                        else selectedIds + entry.item.id
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        selectedIds = if (isChecked) selectedIds + entry.item.id
                                        else selectedIds - entry.item.id
                                    }
                                )
                                if (iconBitmap != null) {
                                    Image(
                                        bitmap = iconBitmap,
                                        contentDescription = null,
                                        modifier = Modifier.size(26.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.localizedName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${entry.areaName} · id ${entry.item.id}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(onClick = { renamingItem = entry }) {
                                    Icon(
                                        imageVector = Icons.Default.Translate,
                                        contentDescription = "Переименовать локализацию",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) { Text("Отмена") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onSave(presetName.ifBlank { "Пресет" }, selectedIds) }
                    ) {
                        Text("Сохранить")
                    }
                }
            }
        }
    }

    renamingItem?.let { target ->
        var editedName by remember(target.item.id) { mutableStateOf(target.localizedName) }
        AlertDialog(
            onDismissRequest = { renamingItem = null },
            title = { Text("Локализация предмета #${target.item.id}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Оригинал Kongying: ${target.item.name}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = editedName,
                        onValueChange = { editedName = it },
                        label = { Text("Отображаемое название (RU)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "Пустое поле сбросит ручной перевод. ID Kongying не меняется.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    onRenameItem(target.item.id, editedName)
                    renamingItem = null
                }) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { renamingItem = null }) { Text("Отмена") }
            }
        )
    }
}
