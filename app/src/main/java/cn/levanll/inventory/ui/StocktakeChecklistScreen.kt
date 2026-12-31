package cn.levanll.inventory.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import cn.levanll.inventory.domain.StocktakeCategory
import cn.levanll.inventory.domain.StocktakeObservation
import cn.levanll.inventory.domain.StocktakeRow
import cn.levanll.inventory.domain.StocktakeSelection
import cn.levanll.inventory.domain.StocktakeState
import cn.levanll.inventory.domain.stocktakeQuantity
import cn.levanll.inventory.i18n.CategoryNames
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.UnitNames
import kotlinx.coroutines.flow.collect

/** Settings child, no competing Inventory modal or stock correction action. */
@Composable
internal fun StocktakeChecklistScreen(vm: MainViewModel, isCurrent: () -> Boolean, onClose: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val parentCurrent by rememberUpdatedState(isCurrent)
    val scope = rememberCoroutineScope()
    val settings by vm.settings.collectAsState()
    val download by vm.download.collectAsState()
    val inventory by vm.inventory.collectAsState()
    val count by vm.physicalCountDialog.collectAsState()
    val stats by vm.statsState.collectAsState()
    val update by vm.originalUpdater.state.collectAsState()
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }

    fun gateWith(
        s: SettingsUiState = vm.settings.value,
        d: DownloadUiState = vm.download.value,
        i: InventoryUiState = vm.inventory.value,
        c: CountDialogState = vm.physicalCountDialog.value,
        st: StatsUiState = vm.statsState.value,
        u: OriginalUpdateUiState = vm.originalUpdater.state.value
    ): Boolean = parentCurrent() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        st.detail is StatsDetailPhase.Closed && !u.busy &&
        recoveryReviewAllowed(s, d, i.allowsRestockAfterExpiry, c === CountDialogState.Closed)

    val controller = remember(vm, scope, lifecycle) {
        StocktakeChecklistController(scope, vm::readStocktakeChecklist) { gateWith() }
    }
    val displayed = controller.state.collectAsState().value
    val allowed = resumed && gateWith(settings, download, inventory, count, stats, update) && gateWith()
    // Selection list expansion is UI-only, bound to this exact rendered
    // Ready instance. No old callback can toggle a replacement visit.
    var choosingCategory by remember(controller, displayed) { mutableStateOf(false) }
    DisposableEffect(controller, lifecycle) {
        fun sync() {
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!gateWith()) controller.preempt()
        }
        val observer = LifecycleEventObserver { _, _ -> sync() }
        lifecycle.addObserver(observer)
        sync()
        onDispose {
            lifecycle.removeObserver(observer)
            controller.dispose()
        }
    }
    LaunchedEffect(vm, controller) { vm.settings.collect { if (!gateWith(s = it) || !gateWith()) controller.preempt() } }
    LaunchedEffect(vm, controller) { vm.download.collect { if (!gateWith(d = it) || !gateWith()) controller.preempt() } }
    LaunchedEffect(vm, controller) { vm.inventory.collect { if (!gateWith(i = it) || !gateWith()) controller.preempt() } }
    LaunchedEffect(vm, controller) { vm.physicalCountDialog.collect { if (!gateWith(c = it) || !gateWith()) controller.preempt() } }
    LaunchedEffect(vm, controller) { vm.statsState.collect { if (!gateWith(st = it) || !gateWith()) controller.preempt() } }
    LaunchedEffect(vm, controller) { vm.originalUpdater.state.collect { if (!gateWith(u = it) || !gateWith()) controller.preempt() } }

    fun close() {
        // Retire the exact local owner before the next Settings root.
        controller.dispose()
        if (parentCurrent()) onClose()
    }
    BackHandler { close() }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .statusBarsPadding().navigationBarsPadding().testTag("stocktake.screen"),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item("back") {
            TextButton(onClick = ::close, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("stocktake.close")) {
                Text(I18n.s("返回设置", "Back to Settings"))
            }
        }
        item("title") {
            Text(I18n.s("分类盘点工作清单", "Stocktake checklist"), style = MaterialTheme.typography.titleLarge)
        }
        item("scope") {
            Text(I18n.s(
                "这是一次清点辅助：账面数量来自最近一次手动读取，含保留的零库存商品，不含已移除商品。勾选表示你已查看，不代表实物数量正确。",
                "A counting aid: recorded quantities come from the last manual read. Includes kept zero-stock items, excludes removed items. Checked means reviewed, not verified physical accuracy."
            ))
        }
        item("lifetime") {
            Text(I18n.s(
                "勾选只留在本次前台页面内存；离开、应用退到后台或读取失败会清空。不会写库存、导出、上传或恢复；需要调整数量时，返回库存页使用已有实盘盘点。",
                "Checks exist only in this foreground page's memory; leaving, backgrounding the app, or a failed read clears them. No stock write, export, upload or restore. To adjust quantities, return to Inventory and use the existing physical count."
            ))
        }
        if (!allowed) item("blocked") {
            Text(I18n.s("暂不可用。请等待初始化或当前库存、更新操作结束。",
                "Temporarily unavailable. Wait for initialization or the current stock/update operation."))
        } else {
            if (displayed !is StocktakeState.Loading) item("read") {
                TextButton(onClick = { controller.read(displayed) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("stocktake.read")) {
                    Text(if (displayed is StocktakeState.Ready) I18n.s("重新读取", "Read again")
                        else I18n.s("读取清单", "Read checklist"))
                }
            }
            when (val current = displayed) {
                is StocktakeState.Idle -> item("idle") {
                    Text(I18n.s("尚未读取。", "Not read yet."))
                }
                is StocktakeState.Loading -> item("loading") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        CircularProgressIndicator(Modifier.testTag("stocktake.loading"))
                        Text(I18n.s("正在读取…", "Reading…"))
                    }
                }
                is StocktakeState.Unavailable -> item("unavailable") {
                    val message = when (current.observation) {
                        StocktakeObservation.TooMany -> I18n.s(
                            "库存或分类超过本次上限（各 500 项）；不显示部分清单。",
                            "Stock or categories exceed the checklist limits (500 each); no partial list.")
                        StocktakeObservation.TooMuchText -> I18n.s(
                            "库存文字超过读取上限；不显示部分清单。",
                            "Stock text exceeds read limits; no partial list.")
                        else -> I18n.s("本次读取未完成；不显示部分清单。", "Read not completed; no partial list.")
                    }
                    Text(message, Modifier.testTag("stocktake.unavailable"))
                }
                is StocktakeState.Ready -> {
                    item("category") {
                        Column {
                            val selected = (current.selection as? StocktakeSelection.Exact)?.category
                            Text(I18n.s("范围：", "Scope: ") + (selected?.let(::stocktakeCategoryLabel)
                                ?: I18n.s("全部分类", "All categories")))
                            TextButton(onClick = {
                                if (controller.state.value === current && gateWith()) choosingCategory = !choosingCategory
                            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("stocktake.choose")) {
                                Text(if (choosingCategory) I18n.s("返回清单", "Back to checklist")
                                    else I18n.s("选择分类", "Choose category"))
                            }
                        }
                    }
                    if (choosingCategory) {
                        item("all") {
                            TextButton(onClick = { controller.select(current, StocktakeSelection.All) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("stocktake.category.all")) {
                                Text(I18n.s("全部分类", "All categories"))
                            }
                        }
                        items(current.snapshot.categories, key = { "category.${it.id ?: "none"}" }) { category ->
                            TextButton(onClick = { controller.select(current, StocktakeSelection.Exact(category)) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .testTag("stocktake.category.${category.id ?: "none"}")) {
                                Text(stocktakeCategoryLabel(category), Modifier.fillMaxWidth())
                            }
                        }
                    } else {
                        item("progress") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(I18n.s("已查看 ${current.reviewedVisibleCount} / ${current.visibleRows.size} 项",
                                    "Reviewed ${current.reviewedVisibleCount} / ${current.visibleRows.size} items"),
                                    Modifier.testTag("stocktake.progress"))
                                Text(I18n.s("库存可能已变更。重新读取时，仅保留此次仍完全匹配的勾选。",
                                    "Stock may have changed. Reading again keeps checks only for rows that still match the previous observation."))
                            }
                        }
                        item("filter") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(if (current.onlyUnchecked)
                                    I18n.s("当前仅显示未查看 ${current.displayedRows.size} 项",
                                        "Showing only ${current.displayedRows.size} unchecked items")
                                else I18n.s("当前范围显示全部商品", "Showing all items in this scope"),
                                    Modifier.testTag("stocktake.filter.status"))
                                TextButton(onClick = { controller.setOnlyUnchecked(current, !current.onlyUnchecked) },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        .testTag("stocktake.filter.unchecked")) {
                                    Text(if (current.onlyUnchecked) I18n.s("显示全部", "Show all")
                                        else I18n.s("仅显示未查看", "Show unchecked only"))
                                }
                            }
                        }
                        if (current.visibleRows.isEmpty()) item("empty") {
                            Text(I18n.s("本次没有保留商品。", "No retained items in this read."))
                        } else if (current.displayedRows.isEmpty()) item("allReviewed") {
                            Text(I18n.s("当前范围已全部查看。勾选不代表实物数量正确；显示全部后可取消勾选。",
                                "All items in this scope are reviewed. Checks do not verify physical quantities; show all items to uncheck."),
                                Modifier.testTag("stocktake.filter.allReviewed"))
                        }
                        items(current.displayedRows, key = { "row.${it.id}" }) { row ->
                            StocktakeCheckRow(row, row.id in current.reviewed) {
                                controller.mark(current, row, it)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun stocktakeCategoryLabel(category: StocktakeCategory): String =
    if (category.id == null) I18n.s("未分类", "Uncategorized")
    else category.path.joinToString(" / ") { CategoryNames.of(it.name) } + " (#${category.id})"

@Composable
private fun StocktakeCheckRow(row: StocktakeRow, checked: Boolean, onChecked: (Boolean) -> Unit) {
    val label = row.name + (if (row.spec.isEmpty()) "" else " (${row.spec})") + " (#${row.id})"
    val path = stocktakeCategoryLabel(row.category)
    val quantity = stocktakeQuantity(row.quantityCents) + " " + UnitNames.of(row.unit)
    val recorded = I18n.s("账面：$quantity", "Recorded: $quantity")
    val zero = if (row.quantityCents == 0L) I18n.s("已用完（保留）", "Used up (kept)") else ""
    val accessible = listOf(label, path, recorded, zero).filter { it.isNotEmpty() }.joinToString("; ")
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .testTag("stocktake.row.${row.id}")
            .semantics { contentDescription = accessible }
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChecked)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Column(Modifier.weight(1f).clearAndSetSemantics {}) {
            Text(label)
            Text(path)
            Text(recorded)
            if (zero.isNotEmpty()) Text(zero)
        }
    }
}
