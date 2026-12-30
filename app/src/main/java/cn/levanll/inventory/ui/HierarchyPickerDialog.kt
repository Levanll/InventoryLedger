package cn.levanll.inventory.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.levanll.inventory.domain.CategoryHierarchyObservation
import cn.levanll.inventory.domain.HierarchyPathSegment
import cn.levanll.inventory.i18n.CategoryNames
import cn.levanll.inventory.i18n.I18n

@Composable
internal fun HierarchyPickerEntryButton(
    selection: HierarchyFilterSelection?, enabled: Boolean, onOpen: () -> Unit
) {
    val description = selection?.let { I18n.s("已选分类 #${it.selectedId}", "Chosen category #${it.selectedId}") }
    TextButton(
        onClick = onOpen, enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("hierarchy-picker.open")
            .semantics { description?.let { stateDescription = it } }
    ) {
        Text(
            if (selection == null) I18n.s("分类筛选", "Category filter")
            else I18n.s("分类筛选 · 已选", "Category filter · selected"),
            Modifier.fillMaxWidth(), textAlign = TextAlign.Center
        )
    }
}

@Composable
internal fun hierarchyInventoryFailureMessage(failure: HierarchyFilterFailure?): String = when (failure) {
    HierarchyFilterFailure.SELECTION_UNAVAILABLE ->
        I18n.s("此前选择的分类已变化或不可用。请重新选择或清除分类筛选。", "The chosen category changed or is unavailable. Choose again or clear the filter.")
    HierarchyFilterFailure.TOO_MANY_CATEGORIES ->
        I18n.s("分类数量超过可读取的上限。请重新选择或清除分类筛选。", "Too many categories to read. Choose again or clear the filter.")
    HierarchyFilterFailure.TOO_MUCH_CATEGORY_TEXT ->
        I18n.s("分类文字超过可读取的上限。请重新选择或清除分类筛选。", "Category text exceeds the read limit. Choose again or clear the filter.")
    HierarchyFilterFailure.UNSUPPORTED, HierarchyFilterFailure.INVALID_REQUEST ->
        I18n.s("无法确认此前选择的分类。请重新选择或清除分类筛选。", "The chosen category could not be verified. Choose again or clear the filter.")
    HierarchyFilterFailure.READ_FAILED ->
        I18n.s("无法读取当前分类的库存。可重试、重新选择或清除筛选。", "Could not read inventory for this category. Retry, choose again, or clear the filter.")
    null -> I18n.s("无法读取当前分类的库存。请重新选择或清除筛选。", "Could not read inventory for this category. Choose again or clear the filter.")
}

@Composable
private fun PickerPath(projection: List<HierarchyPathDisplaySegment>, tag: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        projection.forEachIndexed { index, display ->
            Text(
                I18n.s("第 ${index + 1} 级 · #${display.segment.id}", "Level ${index + 1} · #${display.segment.id}"),
                Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium
            )
            // Render precisely the same values which passed ordinary bounds.
            display.variants.forEach { (variant, value) ->
                when (variant) {
                    HierarchyPathVariant.DISPLAY ->
                        Text(value, Modifier.fillMaxWidth().testTag("$tag.segment.${index + 1}"))
                    HierarchyPathVariant.RAW ->
                        Text(value, Modifier.fillMaxWidth().testTag("$tag.raw.${index + 1}"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    HierarchyPathVariant.RAW_FALLBACK ->
                        Text(I18n.s("请查看完整路径", "View full path"), Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** Long summary carries exact segment identities, with a deliberate full-path
 * action rather than presenting an abbreviated name as the complete path. */
@Composable
private fun PickerPathIds(path: List<HierarchyPathSegment>) {
    Column(Modifier.fillMaxWidth()) {
        path.forEachIndexed { index, part ->
            Text(I18n.s("第 ${index + 1} 级 · #${part.id}", "Level ${index + 1} · #${part.id}"),
                Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** Bounded read-only graph, one deliberate row action; no mutation of graph
 * or inventory data. Long path text is in the scroll body, not the title or
 * persistent Close control.
 */
@Composable
internal fun HierarchyPickerDialog(
    state: HierarchyPickerState.Owned,
    isCurrent: (HierarchyPickerState.Owned) -> Boolean,
    onChoose: (HierarchyPickerRowEntry) -> Unit,
    onRetry: (HierarchyPickerState.Terminal) -> Unit,
    onClear: (HierarchyPickerState.Owned) -> Unit,
    onClose: (HierarchyPickerRequest) -> Unit
) {
    // A phase replacement (including Loading -> Terminal under the same
    // controller request) owns a fresh local list and disposes the old page.
    val navigation = remember(state) { HierarchyPathNavigation(state, isCurrent) }
    DisposableEffect(navigation) { onDispose { navigation.dispose() } }
    val page by navigation.page.collectAsState()
    val displayedPage = page
    val selected = state.request.entry.displayed.hierarchySelection
    val selectedReady = state.request.entry.displayed.ownsVisibleRows &&
        !state.request.entry.displayed.loading && !state.request.entry.displayed.filterLoadFailed
    Dialog(
        onDismissRequest = { onClose(state.request) },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.90f).testTag("hierarchy-picker.dialog"),
            shape = MaterialTheme.shapes.large
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(
                    if (displayedPage is HierarchyPathPage.Details) I18n.s("分类路径", "Category path")
                    else I18n.s("分类筛选", "Category filter"),
                    Modifier.fillMaxWidth().testTag("hierarchy-picker.title"), style = MaterialTheme.typography.titleMedium
                )
                val details = displayedPage as? HierarchyPathPage.Details
                val path = when (val content = details?.content) {
                    is HierarchyPathDetails.GraphRow -> content.entry.row.path
                    is HierarchyPathDetails.Historical -> content.selection.rawPath
                    null -> emptyList()
                }
                val language = I18n.lang
                // Materialize fragments only for the one open details view.
                val chunks = remember(details, language) {
                    if (details == null) emptyList() else hierarchyDetailsChunks(path, CategoryNames::of)
                }
                // A new local page has its own viewport; never open a long
                // details view at the previous category-list scroll offset.
                key(displayedPage) {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag("hierarchy-picker.list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    when (displayedPage) {
                    is HierarchyPathPage.Processing -> item(key = "processing") {
                        Text(I18n.s("正在处理…", "Working…"), Modifier.fillMaxWidth())
                    }
                    is HierarchyPathPage.Details -> {
                        item(key = "details.identity") {
                            Text(
                                if (displayedPage.content is HierarchyPathDetails.Historical)
                                    I18n.s("此前选择的路径 #${path.last().id}", "Previously chosen path #${path.last().id}")
                                else I18n.s("分类 #${path.last().id}", "Category #${path.last().id}"),
                                Modifier.fillMaxWidth().testTag("hierarchy-picker.details.identity"),
                                style = MaterialTheme.typography.titleSmall
                            )
                        }
                        items(chunks, key = { "detail.${it.key}" }) { chunk ->
                            // A separate Lazy item per bounded text fragment.
                            // Never place the entire multiline path in one Column.
                            Column(Modifier.fillMaxWidth()) {
                                if (chunk.index == 1) Text(
                                    I18n.s("第 ${chunk.level} 级 · #${chunk.categoryId}", "Level ${chunk.level} · #${chunk.categoryId}"),
                                    Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelMedium
                                )
                                if (chunk.index == 1 && chunk.variant != HierarchyPathVariant.DISPLAY) Text(
                                    if (chunk.variant == HierarchyPathVariant.RAW_FALLBACK)
                                        I18n.s("原始名称（翻译超出显示上限）", "Original name (translation exceeds display limit)")
                                    else I18n.s("原始名称", "Original name"),
                                    Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    I18n.s("片段 ${chunk.index}/${chunk.total}", "Part ${chunk.index}/${chunk.total}"),
                                    Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(chunk.text, Modifier.fillMaxWidth().testTag("hierarchy-picker.details.chunk.${chunk.key}"))
                            }
                        }
                        val graphEntry = (displayedPage.content as? HierarchyPathDetails.GraphRow)?.entry
                        if (graphEntry != null) item(key = "details.choose") {
                            val id = graphEntry.row.category.id
                            PickerButton(I18n.s("筛选分类 #$id", "Filter category #$id"), "hierarchy-picker.details.choose.$id") {
                                navigation.chooseDetails(displayedPage, onChoose)
                            }
                        }
                    }
                    is HierarchyPathPage.Categories -> {
                    if (selected != null) {
                        item(key = "selected") {
                            Column(Modifier.fillMaxWidth().testTag("hierarchy-picker.selected")) {
                                Text(I18n.s("已选择的分类", "Chosen category"), Modifier.fillMaxWidth(),
                                    style = MaterialTheme.typography.titleSmall)
                                val projection = hierarchyPathDisplayProjection(selected.rawPath, CategoryNames::of)
                                if (ordinaryHierarchyProjection(projection)) {
                                    PickerPath(projection, "hierarchy-picker.selected")
                                } else {
                                    PickerPathIds(selected.rawPath)
                                    PickerButton(I18n.s("查看完整路径", "View full path"), "hierarchy-picker.selected.details") {
                                        navigation.viewHistorical(displayedPage)
                                    }
                                }
                                if (!selectedReady) Text(
                                    I18n.s("这是此前选择的路径，当前库存未确认。", "Previously chosen path; current inventory is unconfirmed."),
                                    Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                PickerButton(I18n.s("清除分类筛选", "Clear category filter"), "hierarchy-picker.clear") {
                                    navigation.clear(displayedPage, onClear)
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                    when (state) {
                        is HierarchyPickerState.Loading -> item(key = "loading") {
                            Text(I18n.s("正在读取分类…", "Reading categories…"),
                                Modifier.fillMaxWidth().testTag("hierarchy-picker.loading"))
                        }
                        is HierarchyPickerState.Terminal -> when (val result = state.observation) {
                            is CategoryHierarchyObservation.Ready -> {
                                if (result.hierarchy.rows.isEmpty()) item(key = "empty") {
                                    Text(I18n.s("未找到分类。", "No categories found."),
                                        Modifier.fillMaxWidth().testTag("hierarchy-picker.empty"))
                                }
                                items(result.hierarchy.rows, key = { it.category.id }) { row ->
                                    val entry = hierarchyPickerRowForRendered(state, row)
                                    val chosen = selectedReady && selected?.rawPath == row.path
                                    Column(Modifier.fillMaxWidth().testTag("hierarchy-picker.row.${row.category.id}"),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        val projection = hierarchyPathDisplayProjection(row.path, CategoryNames::of)
                                        if (ordinaryHierarchyProjection(projection)) {
                                            PickerPath(projection, "hierarchy-picker.row.${row.category.id}")
                                            PickerButton(
                                                if (chosen) I18n.s("已选分类 #${row.category.id}", "Chosen category #${row.category.id}")
                                                else I18n.s("筛选分类 #${row.category.id}", "Filter category #${row.category.id}"),
                                                "hierarchy-picker.choose.${row.category.id}", enabled = entry != null,
                                                chosen = chosen
                                            ) { entry?.let { navigation.chooseList(displayedPage, it, onChoose) } }
                                        } else {
                                            PickerPathIds(row.path)
                                            PickerButton(
                                                I18n.s("查看完整路径 #${row.category.id}", "View full path #${row.category.id}"),
                                                "hierarchy-picker.details.open.${row.category.id}", enabled = entry != null,
                                                chosen = chosen
                                            ) { entry?.let { navigation.viewRow(displayedPage, it) } }
                                        }
                                        HorizontalDivider()
                                    }
                                }
                            }
                            else -> item(key = "failure") {
                                val message = when (result) {
                                    CategoryHierarchyObservation.TooMany ->
                                        I18n.s("分类数量超过可读取的上限。", "Too many categories to read.")
                                    CategoryHierarchyObservation.TooMuchText ->
                                        I18n.s("分类文字超过可读取的上限。", "Category text exceeds the read limit.")
                                    CategoryHierarchyObservation.Unsupported ->
                                        I18n.s("无法确认分类结构。", "Could not verify the category structure.")
                                    CategoryHierarchyObservation.ReadFailed ->
                                        I18n.s("无法读取分类。", "Could not read categories.")
                                    is CategoryHierarchyObservation.Ready -> error("unreachable")
                                }
                                Text(message, Modifier.fillMaxWidth().testTag("hierarchy-picker.error"))
                                PickerButton(I18n.s("重试", "Retry"), "hierarchy-picker.retry") { navigation.retry(displayedPage, onRetry) }
                            }
                        }
                    }
                    }
                    }
                }
                }
                if (displayedPage is HierarchyPathPage.Details) {
                    PickerButton(I18n.s("返回分类列表", "Back to categories"), "hierarchy-picker.details.back") {
                        navigation.back(displayedPage)
                    }
                }
                // Whole-picker Close, deliberately different from local Back.
                PickerButton(I18n.s("关闭", "Close"), "hierarchy-picker.close") { onClose(state.request) }
            }
        }
    }
}

@Composable
private fun PickerButton(
    label: String, tag: String, enabled: Boolean = true, chosen: Boolean = false, onClick: () -> Unit
) {
    val description = if (chosen) I18n.s("已选择", "Chosen") else null
    TextButton(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
            .semantics { description?.let { stateDescription = it } }
    ) {
        Text(label, Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    }
}
