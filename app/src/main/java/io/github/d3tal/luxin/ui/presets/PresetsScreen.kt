package io.github.d3tal.luxin.ui.presets

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.d3tal.luxin.data.FilterPresetSummary
import io.github.d3tal.luxin.data.KongyingArea
import io.github.d3tal.luxin.data.KongyingItem
import io.github.d3tal.luxin.data.LocalizedNameResolver
import io.github.d3tal.luxin.data.MapIconRepository
import io.github.d3tal.luxin.data.StarterPresetKind
import io.github.d3tal.luxin.ui.components.ChipShape
import io.github.d3tal.luxin.ui.components.EmptyState
import io.github.d3tal.luxin.ui.components.GoldProgressBar
import io.github.d3tal.luxin.ui.components.LuxinCard
import io.github.d3tal.luxin.ui.components.ScreenHeader
import io.github.d3tal.luxin.ui.progress.CountPair
import io.github.d3tal.luxin.ui.theme.Spacing

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PresetsScreen(
    presets: List<FilterPresetSummary>,
    presetCounts: Map<Long, CountPair>,
    hasCatalog: Boolean,
    onTogglePreset: (Long) -> Unit,
    onCreatePreset: () -> Unit,
    onEditPreset: (FilterPresetSummary) -> Unit,
    onDeletePreset: (Long) -> Unit,
    onCreateStarterPreset: (StarterPresetKind) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var pendingDelete by remember { mutableStateOf<FilterPresetSummary?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = Spacing.l)
    ) {
        ScreenHeader(
            title = "Пресеты",
            subtitle = if (presets.isEmpty()) {
                "Наборы меток для оверлея"
            } else {
                "Активно: ${presets.count { it.enabled }} из ${presets.size}"
            }
        ) {
            FilledTonalButton(
                onClick = onCreatePreset,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = Spacing.m, vertical = Spacing.s)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(Spacing.xs))
                Text("Создать")
            }
        }

        if (presets.isEmpty()) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                EmptyState(
                    icon = Icons.Default.FilterList,
                    title = "Нет сохранённых пресетов",
                    message = if (hasCatalog) {
                        "Добавьте готовый стартовый пресет или соберите свой список предметов."
                    } else {
                        "Синхронизируйте базу Kongying в настройках, чтобы добавить стартовые пресеты или создать свой."
                    }
                ) {
                    Spacer(Modifier.height(Spacing.s))
                    if (hasCatalog) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(Spacing.s, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(Spacing.s)
                        ) {
                            for (kind in StarterPresetKind.entries) {
                                OutlinedButton(
                                    onClick = { onCreateStarterPreset(kind) },
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(Spacing.xs))
                                    Text(kind.displayName)
                                }
                            }
                        }
                    } else {
                        Button(onClick = onOpenSettings, shape = RoundedCornerShape(12.dp)) {
                            Text("Перейти в настройки")
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(top = Spacing.s, bottom = Spacing.xl),
                verticalArrangement = Arrangement.spacedBy(Spacing.m)
            ) {
                items(presets, key = { it.id }) { preset ->
                    val counts = presetCounts[preset.id]
                    PresetCard(
                        preset = preset,
                        counts = counts,
                        onToggle = { onTogglePreset(preset.id) },
                        onEdit = { onEditPreset(preset) },
                        onDelete = { pendingDelete = preset }
                    )
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Удалить пресет?") },
            text = {
                Text("Пресет «${target.name}» будет удалён. Прогресс собранных меток останется нетронутым.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeletePreset(target.id)
                        pendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Отмена") }
            }
        )
    }
}

@Composable
private fun PresetCard(
    preset: FilterPresetSummary,
    counts: CountPair?,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    LuxinCard(onClick = onEdit, contentPadding = 16) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Switch(
                checked = preset.enabled,
                onCheckedChange = { onToggle() }
            )
            Spacer(Modifier.width(Spacing.m))
            Column(Modifier.weight(1f)) {
                Text(
                    text = preset.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = if (counts != null && counts.total > 0) {
                    "${counts.collected} / ${counts.total} · предметов: ${preset.itemIds.size}"
                } else {
                    "Предметов: ${preset.itemIds.size}"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onEdit) {
                Icon(
                    imageVector = Icons.Default.Edit,
                    contentDescription = "Редактировать",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Удалить",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (counts != null && counts.total > 0) {
            GoldProgressBar(
                fraction = counts.collected.toFloat() / counts.total,
                height = 6
            )
        }
    }
}

private data class EditorCatalogItem(
    val item: KongyingItem,
    val localizedName: String,
    val areaName: String,
    val searchKey: String
)

private data class TypeFilterOption(
    val typeId: Long,
    val label: String,
    val count: Int
)

/**
 * Full-screen preset editor (Stage 6A.1): search, category/type filter chips, item icons,
 * mini "collected / total" counters, and inline manual RU renaming.
 */
@Composable
fun PresetEditorScreen(
    initialName: String,
    initialItemIds: Set<Long>,
    isCreating: Boolean,
    allItems: List<KongyingItem>,
    allAreas: List<KongyingArea>,
    itemCounts: Map<Long, CountPair>,
    manualOverrides: Map<Pair<String, Long>, String>,
    onDismiss: () -> Unit,
    onSave: (name: String, itemIds: Set<Long>) -> Unit,
    onRenameItem: (itemId: Long, newName: String) -> Unit
) {
    BackHandler(onBack = onDismiss)

    val context = LocalContext.current
    val ruCatalog = remember { LocalizedNameResolver.ruCatalog(context) }
    val iconCatalog = remember { MapIconRepository.catalog(context) }

    var presetName by remember(initialName) { mutableStateOf(initialName) }
    var selectedIds by remember(initialItemIds) { mutableStateOf(initialItemIds) }
    var query by remember { mutableStateOf("") }
    var onlySelected by remember { mutableStateOf(false) }
    var selectedTypeId by remember { mutableStateOf<Long?>(null) }
    var renamingItem by remember { mutableStateOf<EditorCatalogItem?>(null) }

    val areaNamesById = remember(allAreas, manualOverrides) {
        allAreas.associate { area ->
            area.id to LocalizedNameResolver.resolveAreaName(area, manualOverrides, ruCatalog)
        }
    }

    val typeOptions = remember(allItems, manualOverrides) {
        val freq = HashMap<Long, Int>()
        for (item in allItems) {
            for (tid in item.typeIdList) {
                freq[tid] = (freq[tid] ?: 0) + 1
            }
        }
        freq.entries.map { (tid, count) ->
            TypeFilterOption(
                typeId = tid,
                label = LocalizedNameResolver.resolveItemTypeName(tid, manualOverrides, ruCatalog),
                count = count
            )
        }.sortedWith(compareByDescending<TypeFilterOption> { it.count }.thenBy { it.label.lowercase() })
    }

    val displayItems = remember(allItems, areaNamesById, manualOverrides) {
        allItems.map { item ->
            val locName = LocalizedNameResolver.resolveItemName(item, manualOverrides, ruCatalog, iconCatalog)
            val areaName = areaNamesById[item.areaId] ?: "Область #${item.areaId}"
            val enHint = iconCatalog.nameForIconId(item.iconId).orEmpty()
            EditorCatalogItem(
                item = item,
                localizedName = locName,
                areaName = areaName,
                searchKey = "$locName $enHint ${item.name} $areaName ${item.id}".lowercase()
            )
        }.sortedWith(compareBy<EditorCatalogItem> { it.localizedName.lowercase() }.thenBy { it.areaName })
    }

    val filteredItems = remember(displayItems, query, onlySelected, selectedIds, selectedTypeId) {
        val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val activeType = selectedTypeId
        displayItems.filter { entry ->
            if (onlySelected && entry.item.id !in selectedIds) return@filter false
            if (activeType != null && activeType !in entry.item.typeIdList) return@filter false
            tokens.all { tok -> tok in entry.searchKey }
        }
    }

    val hasActiveFilter = query.isNotBlank() || selectedTypeId != null

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.s, vertical = Spacing.s),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                }
                Text(
                    text = if (isCreating) "Новый пресет" else "Редактор пресета",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Button(
                    onClick = { onSave(presetName.trim().ifBlank { "Пресет" }, selectedIds) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.padding(end = Spacing.s)
                ) {
                    Text("Сохранить")
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.l),
                verticalArrangement = Arrangement.spacedBy(Spacing.s)
            ) {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("Название пресета") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Поиск (RU / EN / ZH / ID)") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Очистить")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(Modifier.height(Spacing.s))

            // Selected + category/type filter chips
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = Spacing.l),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s)
            ) {
                item(key = "selected_only") {
                    FilterChip(
                        selected = onlySelected,
                        onClick = { onlySelected = !onlySelected },
                        shape = ChipShape,
                        label = { Text("Выбрано: ${selectedIds.size}") }
                    )
                }
                if (typeOptions.isNotEmpty()) {
                    item(key = "all_types") {
                        FilterChip(
                            selected = selectedTypeId == null,
                            onClick = { selectedTypeId = null },
                            shape = ChipShape,
                            label = { Text("Все категории") }
                        )
                    }
                    items(typeOptions, key = { it.typeId }) { opt ->
                        FilterChip(
                            selected = selectedTypeId == opt.typeId,
                            onClick = {
                                selectedTypeId = if (selectedTypeId == opt.typeId) null else opt.typeId
                            },
                            shape = ChipShape,
                            label = { Text(opt.label) }
                        )
                    }
                }
            }

            if (hasActiveFilter && filteredItems.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.l),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Найдено: ${filteredItems.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = {
                        selectedIds = selectedIds + filteredItems.map { it.item.id }
                    }) {
                        Text("+ Выбрать все")
                    }
                    TextButton(onClick = {
                        selectedIds = selectedIds - filteredItems.mapTo(HashSet()) { it.item.id }
                    }) {
                        Text("− Снять")
                    }
                }
            } else {
                Spacer(Modifier.height(Spacing.xs))
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            if (allItems.isEmpty()) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    EmptyState(
                        icon = Icons.Default.FilterList,
                        title = "Каталог пуст",
                        message = "Синхронизируйте базу Kongying на вкладке «Настройки», чтобы выбирать предметы."
                    )
                }
            } else if (filteredItems.isEmpty()) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    EmptyState(
                        icon = Icons.Default.Search,
                        title = "Ничего не найдено",
                        message = "Попробуйте изменить запрос или сбросить фильтр категории."
                    ) {
                        TextButton(onClick = {
                            query = ""
                            selectedTypeId = null
                            onlySelected = false
                        }) {
                            Text("Сбросить фильтры")
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = Spacing.xl)
                ) {
                    items(filteredItems, key = { it.item.id }) { entry ->
                        val checked = entry.item.id in selectedIds
                        val counts = itemCounts[entry.item.id]
                        val iconBitmap = remember(entry.item.iconId) {
                            MapIconRepository.getBitmapForIconId(context, entry.item.iconId)?.asImageBitmap()
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .clickable {
                                    selectedIds = if (checked) selectedIds - entry.item.id
                                    else selectedIds + entry.item.id
                                }
                                .padding(horizontal = Spacing.s, vertical = Spacing.xs),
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
                                    modifier = Modifier.size(28.dp)
                                )
                                Spacer(Modifier.width(Spacing.m))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = entry.localizedName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val meta = if (counts != null && counts.total > 0) {
                                    "${entry.areaName} · ${counts.collected} / ${counts.total}"
                                } else {
                                    entry.areaName
                                }
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { renamingItem = entry }) {
                                Icon(
                                    imageVector = Icons.Default.Translate,
                                    contentDescription = "Изменить русское название",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    renamingItem?.let { target ->
        var editedName by remember(target.item.id) { mutableStateOf(target.localizedName) }
        AlertDialog(
            onDismissRequest = { renamingItem = null },
            title = { Text("Название предмета #${target.item.id}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text(
                        text = "Оригинал Kongying: ${target.item.name}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
