package io.github.d3tal.luxin.ui.presets

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import io.github.d3tal.luxin.data.filters.BroadFilterIndex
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
                        "Добавьте готовый стартовый пресет или соберите свой набор категорий и предметов."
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
                val metaParts = buildList {
                    if (counts != null && counts.total > 0) add("${counts.collected} / ${counts.total}")
                    if (preset.filterKeys.isNotEmpty()) add("категорий: ${preset.filterKeys.size}")
                    if (preset.itemIds.isNotEmpty()) add("предметов: ${preset.itemIds.size}")
                }
                val subtitle = if (metaParts.isNotEmpty()) metaParts.joinToString(" · ") else "Пустой пресет"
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

private data class DeduplicatedCatalogGroup(
    val key: String,
    val representative: KongyingItem,
    val allItemIds: List<Long>,
    val localizedName: String,
    val areaCount: Int,
    val singleAreaName: String?,
    val typeIds: Set<Long>,
    val collected: Int,
    val total: Int,
    val searchKey: String
)

private data class TypeFilterOption(
    val typeId: Long,
    val label: String,
    val count: Int
)

/**
 * Full-screen preset editor with broad categories tab (default) and
 * name-deduplicated individual items tab (so one item spans all 37 sub-regions in a single row).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresetEditorScreen(
    initialName: String,
    initialItemIds: Set<Long>,
    initialFilterKeys: Set<String>,
    isCreating: Boolean,
    allItems: List<KongyingItem>,
    allAreas: List<KongyingArea>,
    broadFilterIndex: BroadFilterIndex,
    broadFilterCounts: Map<String, CountPair>,
    itemCounts: Map<Long, CountPair>,
    manualOverrides: Map<Pair<String, Long>, String>,
    onDismiss: () -> Unit,
    onSave: (name: String, itemIds: Set<Long>, filterKeys: Set<String>) -> Unit,
    onRenameItem: (itemId: Long, newName: String) -> Unit
) {
    BackHandler(onBack = onDismiss)

    val context = LocalContext.current
    val ruCatalog = remember { LocalizedNameResolver.ruCatalog(context) }
    val iconCatalog = remember { MapIconRepository.catalog(context) }
    val catalog = broadFilterIndex.catalog

    var presetName by remember(initialName) { mutableStateOf(initialName) }
    var selectedIds by remember(initialItemIds) { mutableStateOf(initialItemIds) }
    var selectedFilterKeys by remember(initialFilterKeys) { mutableStateOf(initialFilterKeys) }
    // Default to Categories tab unless editing an older item-only preset with no broad keys.
    var editorTab by remember(isCreating, initialFilterKeys, initialItemIds) {
        mutableIntStateOf(if (!isCreating && initialFilterKeys.isEmpty() && initialItemIds.isNotEmpty()) 1 else 0)
    }
    var query by remember { mutableStateOf("") }
    var onlySelected by remember { mutableStateOf(false) }
    var selectedTypeId by remember { mutableStateOf<Long?>(null) }
    var renamingItem by remember { mutableStateOf<DeduplicatedCatalogGroup?>(null) }

    val areaNamesById = remember(allAreas, manualOverrides) {
        allAreas.associate { area ->
            area.id to LocalizedNameResolver.resolveAreaName(area, manualOverrides, ruCatalog)
        }
    }

    // Group 5,130 per-area Kongying items by localized display name (~1,193 rows instead of 5,130 duplicates).
    val groupedItems = remember(allItems, areaNamesById, itemCounts, manualOverrides) {
        val buckets = LinkedHashMap<String, MutableList<KongyingItem>>(1280)
        for (item in allItems) {
            val locName = LocalizedNameResolver.resolveItemName(item, manualOverrides, ruCatalog, iconCatalog)
            val normKey = locName.trim().lowercase()
            buckets.getOrPut(normKey) { ArrayList(4) }.add(item)
        }
        buckets.entries.map { (normKey, list) ->
            val rep = list.minBy { it.id }
            val locName = LocalizedNameResolver.resolveItemName(rep, manualOverrides, ruCatalog, iconCatalog)
            val ids = list.map { it.id }
            val typeSet = HashSet<Long>()
            val areaIds = HashSet<Long>()
            var sumCollected = 0
            var sumTotal = 0
            val zhHint = HashSet<String>()
            val areaHints = HashSet<String>()
            for (it in list) {
                typeSet.addAll(it.typeIdList)
                areaIds.add(it.areaId)
                zhHint.add(it.name)
                areaNamesById[it.areaId]?.let { an -> areaHints.add(an) }
                val c = itemCounts[it.id]
                if (c != null) {
                    sumCollected += c.collected
                    sumTotal += c.total
                }
            }
            val enHint = iconCatalog.nameForIconId(rep.iconId).orEmpty()
            DeduplicatedCatalogGroup(
                key = normKey,
                representative = rep,
                allItemIds = ids,
                localizedName = locName,
                areaCount = areaIds.size,
                singleAreaName = if (areaIds.size == 1) areaNamesById[rep.areaId] else null,
                typeIds = typeSet,
                collected = sumCollected,
                total = sumTotal,
                searchKey = "$locName $enHint ${zhHint.joinToString(" ")} ${areaHints.joinToString(" ")}".lowercase()
            )
        }.sortedWith(compareByDescending<DeduplicatedCatalogGroup> { it.total }.thenBy { it.localizedName.lowercase() })
    }

    val typeOptions = remember(groupedItems, manualOverrides) {
        val freq = HashMap<Long, Int>()
        for (group in groupedItems) {
            for (tid in group.typeIds) {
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

    val filteredGroups = remember(groupedItems, query, onlySelected, selectedIds, selectedTypeId) {
        val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val activeType = selectedTypeId
        groupedItems.filter { entry ->
            if (onlySelected && entry.allItemIds.none { it in selectedIds }) return@filter false
            if (activeType != null && activeType !in entry.typeIds) return@filter false
            tokens.all { tok -> tok in entry.searchKey }
        }
    }

    val queryTokens = remember(query) {
        query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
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
                    onClick = {
                        onSave(
                            presetName.trim().ifBlank { "Пресет" },
                            selectedIds,
                            selectedFilterKeys
                        )
                    },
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

                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = editorTab == 0,
                        onClick = { editorTab = 0 },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        label = {
                            Text(
                                if (selectedFilterKeys.isNotEmpty()) "Категории (${selectedFilterKeys.size})"
                                else "Категории",
                                maxLines = 1
                            )
                        }
                    )
                    SegmentedButton(
                        selected = editorTab == 1,
                        onClick = { editorTab = 1 },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        label = {
                            Text(
                                if (selectedIds.isNotEmpty()) "Предметы (${selectedIds.size})"
                                else "Предметы",
                                maxLines = 1
                            )
                        }
                    )
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = {
                        Text(if (editorTab == 0) "Поиск категорий и фей" else "Поиск предметов и областей")
                    },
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

            if (editorTab == 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = Spacing.m, vertical = Spacing.s),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for (group in catalog.sortedGroups) {
                        val groupFilters = catalog.filtersByGroup[group.key].orEmpty().filter { flt ->
                            if (queryTokens.isEmpty()) true
                            else {
                                val hay = "${flt.titleRu} ${flt.titleEn} ${group.titleRu} ${flt.key}".lowercase()
                                queryTokens.all { it in hay }
                            }
                        }
                        if (groupFilters.isEmpty()) continue
                        item(key = "ed_grp_${group.key}") {
                            Text(
                                text = group.titleRu.uppercase(),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = Spacing.s, vertical = Spacing.s)
                            )
                        }
                        items(groupFilters, key = { "ed_flt_${it.key}" }) { filter ->
                            val isChild = catalog.filtersByGroup[group.key].orEmpty().any { filter.key in it.children }
                            val checked = broadFilterIndex.isFilterEffectiveEnabled(filter.key, selectedFilterKeys)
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
                                        if (checked) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                                        else Color.Transparent
                                    )
                                    .clickable {
                                        selectedFilterKeys = broadFilterIndex.toggleFilterKey(selectedFilterKeys, filter.key)
                                    }
                                    .padding(horizontal = Spacing.xs, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = {
                                        selectedFilterKeys = broadFilterIndex.toggleFilterKey(selectedFilterKeys, filter.key)
                                    }
                                )
                                if (iconBitmap != null) {
                                    Image(
                                        bitmap = iconBitmap,
                                        contentDescription = null,
                                        modifier = Modifier.size(26.dp)
                                    )
                                    Spacer(Modifier.width(Spacing.s))
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = filter.titleRu,
                                        style = if (filter.isBroad) MaterialTheme.typography.titleSmall
                                        else MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (counts != null && counts.total > 0) {
                                        Text(
                                            text = "${counts.collected} / ${counts.total}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Selected + category/type filter chips for deduplicated items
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
                                label = { Text("Все типы") }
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

                if (hasActiveFilter && filteredGroups.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.l),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Найдено: ${filteredGroups.size}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            selectedIds = selectedIds + filteredGroups.flatMap { it.allItemIds }
                        }) {
                            Text("+ Выбрать все")
                        }
                        TextButton(onClick = {
                            selectedIds = selectedIds - filteredGroups.flatMapTo(HashSet()) { it.allItemIds }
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
                } else if (filteredGroups.isEmpty()) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        EmptyState(
                            icon = Icons.Default.Search,
                            title = "Ничего не найдено",
                            message = "Попробуйте изменить запрос или сбросить фильтр типа."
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
                        items(filteredGroups, key = { it.key }) { entry ->
                            val selectedInGroup = entry.allItemIds.count { it in selectedIds }
                            val allChecked = selectedInGroup == entry.allItemIds.size
                            val iconBitmap = remember(entry.representative.iconId) {
                                MapIconRepository.getBitmapForIconId(context, entry.representative.iconId)?.asImageBitmap()
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .clickable {
                                        selectedIds = if (allChecked) selectedIds - entry.allItemIds.toSet()
                                        else selectedIds + entry.allItemIds
                                    }
                                    .padding(horizontal = Spacing.s, vertical = Spacing.xs),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = allChecked,
                                    onCheckedChange = { isChecked ->
                                        selectedIds = if (isChecked) selectedIds + entry.allItemIds
                                        else selectedIds - entry.allItemIds.toSet()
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
                                    val areaLabel = when {
                                        entry.singleAreaName != null -> entry.singleAreaName
                                        selectedInGroup in 1 until entry.allItemIds.size ->
                                            "выбрано $selectedInGroup из ${entry.allItemIds.size} обл."
                                        else -> "областей: ${entry.areaCount}"
                                    }
                                    val meta = if (entry.total > 0) {
                                        "$areaLabel · ${entry.collected} / ${entry.total}"
                                    } else {
                                        areaLabel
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
    }

    renamingItem?.let { target ->
        var editedName by remember(target.representative.id) { mutableStateOf(target.localizedName) }
        AlertDialog(
            onDismissRequest = { renamingItem = null },
            title = { Text("Переименовать предмет") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text(
                        text = "Оригинал: ${target.representative.name}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = editedName,
                        onValueChange = { editedName = it },
                        label = { Text("Название") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "Оставьте поле пустым, чтобы вернуть стандартное название.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    for (id in target.allItemIds) {
                        onRenameItem(id, editedName)
                    }
                    renamingItem = null
                }) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { renamingItem = null }) { Text("Отмена") }
            }
        )
    }
}
