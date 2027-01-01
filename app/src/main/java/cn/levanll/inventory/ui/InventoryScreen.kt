package cn.levanll.inventory.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.levanll.inventory.i18n.I18n
import androidx.compose.ui.draw.rotate
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import cn.levanll.inventory.i18n.UnitNames
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.i18n.CategoryNames
import cn.levanll.inventory.data.dao.CategoryStat
import cn.levanll.inventory.data.dao.ItemWithCategory
import cn.levanll.inventory.domain.Constants
import cn.levanll.inventory.domain.ExpiryStatus
import kotlinx.coroutines.flow.collect

private const val USED_UP_ADD_QUANTITY = 1.0

@Composable
private fun InventoryWindowStatus(
    presentation: InventoryWindowPresentation,
    count: Int,
    enabled: Boolean,
    onMore: () -> Unit
) {
    val message = when (presentation) {
        InventoryWindowPresentation.HIDDEN -> return
        InventoryWindowPresentation.MORE -> I18n.s(
            "已加载 ${count} 项有库存商品。读取时还有更多匹配项。",
            "${count} in-stock entries loaded. More matches found in that read."
        )
        InventoryWindowPresentation.CAP -> I18n.s(
            "已加载 ${count} 项有库存商品（显示上限）。读取时还有更多匹配项。请缩小搜索范围或分类筛选。",
            "${count} in-stock entries loaded (limit). More matches found in that read. Refine search or category."
        )
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            message,
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium
        )
        if (presentation == InventoryWindowPresentation.MORE) {
            TextButton(
                onClick = onMore,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Text(
                    I18n.s("显示更多", "Show more"),
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/**
 * 库存总览
 *
 * 三个视觉层次的取舍：
 *   1. 分类路径用「·」分隔且逐级变浅，用户一眼能看出层级
 *   2. 保质期做成右侧徽标而非整行变色，避免列表变成一片红黄
 *   3. 数量与加减按钮固定在右侧，形成垂直对齐的视觉柱，扫视效率高
 */
@Composable
fun InventoryScreen(
    vm: MainViewModel,
    onOpenInbound: (Long?) -> Unit,
    isInboundShowing: () -> Boolean = { false },
    isInventoryShowing: () -> Boolean = { true }
) {
    val state by vm.inventory.collectAsState()
    val windowEntry = remember(vm) { InventoryWindowEntryLifetime() }
    val inventoryVisibility = rememberUpdatedState(isInventoryShowing)
    DisposableEffect(windowEntry) {
        windowEntry.attach()
        onDispose { windowEntry.dispose() }
    }
    // Both surfaces describe the same moment for this inventory snapshot.
    val expiryAsOfMillis = remember(state.items, state.expiredOnLaunch) {
        System.currentTimeMillis()
    }
    var dismissLow by remember { mutableStateOf(false) }
    var dismissExpiring by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<ItemWithCategory?>(null) }
    var pendingUsedUpDelete by remember { mutableStateOf<ItemWithCategory?>(null) }
    val countDialog by vm.physicalCountDialog.collectAsState()
    val restockScope = rememberCoroutineScope()
    val inboundVisibility = rememberUpdatedState(isInboundShowing)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val picker = remember(vm, restockScope, lifecycle) {
        HierarchyPickerController(restockScope, { vm.inventory.value }, vm::readCategoryHierarchy,
            vm::applyHierarchySelection, clearSelection = { displayed ->
                if (vm.inventory.value !== displayed || displayed.hierarchySelection == null) false
                else { vm.setCategory(null); true }
            })
    }
    val pickerState by picker.state.collectAsState()
    var pickerEpoch by remember(picker) { mutableStateOf<Any?>(null) }
    DisposableEffect(picker, lifecycle) {
        picker.attach()
        fun syncPickerLifecycle() {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) pickerEpoch = picker.resume()
            else { picker.pause(); pickerEpoch = null }
        }
        val observer = LifecycleEventObserver { _, _ -> syncPickerLifecycle() }
        syncPickerLifecycle()
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            picker.dispose()
        }
    }
    val restock = remember(vm, restockScope, picker) {
        RestockDialogController(restockScope, vm::readRestockNeeds, vm::readExpiryReview) {
            vm.inventory.value.allowsRestockAfterExpiry && picker.isClosed() &&
                !inboundVisibility.value() && inventoryModalPriority(
                vm.physicalCountDialog.value != CountDialogState.Closed,
                pendingDelete != null, pendingUsedUpDelete != null,
                vm.inventory.value.expiredOnLaunch.isNotEmpty()
            ) == InventoryModalPriority.NONE
        }
    }
    val restockState by restock.state.collectAsState()
    val inboundShowing = isInboundShowing()
    val inventoryShowing = isInventoryShowing()
    var journalResumed by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    val journal = remember(vm, restockScope, restock, lifecycle, picker) {
        ItemJournalUiController(restockScope, vm::readItemJournal, { vm.inventory.value }) {
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                inventoryVisibility.value() && !inboundVisibility.value() &&
                vm.inventory.value.allowsRestockAfterExpiry && restock.isClosed() && picker.isClosed() &&
                inventoryModalPriority(
                    vm.physicalCountDialog.value != CountDialogState.Closed,
                    pendingDelete != null, pendingUsedUpDelete != null,
                    vm.inventory.value.expiredOnLaunch.isNotEmpty()
                ) == InventoryModalPriority.NONE
        }
    }
    val journalState by journal.state.collectAsState()
    var journalEpoch by remember(journal) { mutableStateOf<Any?>(null) }
    DisposableEffect(journal, lifecycle) {
        journal.attach()
        fun syncJournalLifecycle() {
            val resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (resumed) {
                journalEpoch = journal.resume()
                journalResumed = true
            } else {
                journal.pause()
                journalEpoch = null
                journalResumed = false
            }
        }
        val observer = LifecycleEventObserver { _, _ -> syncJournalLifecycle() }
        syncJournalLifecycle()
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            journal.dispose()
        }
    }
    // Fresh owner checks, including updates that arrive independently of clicks.
    LaunchedEffect(vm, journal) { vm.inventory.collect { journal.preemptIfIneligible() } }
    LaunchedEffect(vm, journal) { vm.physicalCountDialog.collect { journal.preemptIfIneligible() } }
    LaunchedEffect(restock, journal) { restock.state.collect { journal.preemptIfIneligible() } }
    LaunchedEffect(vm, picker) { vm.inventory.collect { picker.preemptIfIneligible() } }
    LaunchedEffect(vm, picker) { vm.physicalCountDialog.collect { picker.preemptIfIneligible() } }
    LaunchedEffect(restock, picker) { restock.state.collect { picker.preemptIfIneligible() } }
    LaunchedEffect(journal, picker) { journal.state.collect { picker.preemptIfIneligible() } }
    DisposableEffect(restock) { onDispose { restock.dispose() } }
    LaunchedEffect(restock, inboundShowing) {
        if (isInboundShowing()) restock.preempt()
    }
    // Observe the actual VM state, not just the last composed value.
    LaunchedEffect(vm, restock) {
        vm.inventory.collect {
            if (!vm.inventory.value.allowsRestockAfterExpiry && !restock.isClosed()) restock.preempt()
        }
    }
    LaunchedEffect(vm, restock) {
        vm.physicalCountDialog.collect { if (vm.physicalCountDialog.value != CountDialogState.Closed) restock.preempt() }
    }
    val priority = inventoryModalPriority(
        countDialog != CountDialogState.Closed, pendingDelete != null,
        pendingUsedUpDelete != null, state.expiredOnLaunch.isNotEmpty()
    )
    LaunchedEffect(journal, priority, inboundShowing, inventoryShowing, journalResumed, journalEpoch) {
        journal.preemptIfIneligible()
    }
    LaunchedEffect(picker, priority, inboundShowing, inventoryShowing, pickerEpoch) {
        picker.preemptIfIneligible()
    }
    val renderedEntry = HierarchyScreenEntry(state, pickerEpoch)
    fun livePriority(): InventoryModalPriority = inventoryModalPriority(
        vm.physicalCountDialog.value != CountDialogState.Closed,
        pendingDelete != null, pendingUsedUpDelete != null, vm.inventory.value.expiredOnLaunch.isNotEmpty()
    )
    fun canContinuePicker(): Boolean =
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            inventoryVisibility.value() && !inboundVisibility.value() &&
            vm.inventory.value.allowsRestockAfterExpiry && livePriority() == InventoryModalPriority.NONE &&
            restock.isClosed() && journal.isClosed()
    fun hierarchyLive(): HierarchyScreenLive = HierarchyScreenLive(
        vm.inventory.value, picker.currentEpoch(), inventoryVisibility.value(), inboundVisibility.value(),
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
        livePriority() == InventoryModalPriority.NONE && restock.isClosed() && journal.isClosed()
    )
    val pickerEntryEnabled = state.allowsRestockAfterExpiry && !inboundShowing && inventoryShowing &&
        pickerEpoch != null && priority == InventoryModalPriority.NONE &&
        restockState === RestockDialogState.Closed && journalState === ItemJournalUiState.Closed &&
        pickerState === HierarchyPickerState.Closed
    val reviewEntryEnabled = state.allowsRestockAfterExpiry && !inboundShowing &&
        priority == InventoryModalPriority.NONE && restockState === RestockDialogState.Closed &&
        journalState === ItemJournalUiState.Closed && pickerState === HierarchyPickerState.Closed
    val countEntryEnabled = priority == InventoryModalPriority.NONE &&
        restockState === RestockDialogState.Closed && state.ownsVisibleRows && !inboundShowing &&
        journalState === ItemJournalUiState.Closed && pickerState === HierarchyPickerState.Closed
    val journalEntryEnabled = reviewEntryEnabled && state.ownsVisibleRows &&
        !state.loading && !state.filterLoadFailed && inventoryShowing && journalResumed && journalEpoch != null
    // Direct callbacks are not already-authorized asynchronous stock outcomes.
    // Re-read every modal/overlay gate at the callback, not a composed boolean.
    fun canStartInventoryAction(): Boolean =
        picker.isClosed() && journal.isClosed() && restock.isClosed() && !isInboundShowing() && inventoryModalPriority(
            vm.physicalCountDialog.value != CountDialogState.Closed,
            pendingDelete != null, pendingUsedUpDelete != null,
            vm.inventory.value.expiredOnLaunch.isNotEmpty()
        ) == InventoryModalPriority.NONE

    // Direct callback admission is distinct from pure render/priority checks.
    fun admitAction(action: HierarchyScreenAction, requireOldGate: Boolean = false): Boolean =
        picker.isClosed() && (!requireOldGate || canStartInventoryAction()) &&
            hierarchyScreenAllows(renderedEntry, hierarchyLive(), action) && picker.admitCompetingAction()
    fun admitRow(entry: HierarchyScreenEntry, row: ItemJournalEntry?): Boolean =
        canStartInventoryAction() && hierarchyScreenAllowsRow(entry, row, hierarchyLive()) &&
            picker.admitCompetingAction()
    fun admitGroup(entry: HierarchyScreenEntry, group: HierarchyScreenGroup?): Boolean =
        picker.isClosed() && hierarchyScreenAllowsGroup(entry, group, hierarchyLive()) &&
            picker.admitCompetingAction()
    // Existing current modal decisions can preempt a picker; stale callbacks
    // cannot act beneath a new picker. When closed retain their prior behavior.
    fun pickerAllowsExistingModal(isCurrent: () -> Boolean): Boolean {
        if (!hierarchyScreenAllowsExistingModal(renderedEntry, hierarchyLive(), isCurrent())) return false
        if (!picker.isClosed()) {
            if (!isCurrent()) return false
            picker.preempt()
            if (!picker.isClosed() || !isCurrent() ||
                !hierarchyScreenAllowsExistingModal(renderedEntry, hierarchyLive(), true)) return false
        }
        return if (isCurrent()) picker.admitCompetingAction() else picker.isClosed()
    }
    fun currentDeleteDecision(expected: InventoryModalPriority, target: ItemWithCategory): Boolean =
        livePriority() == expected && when (expected) {
            InventoryModalPriority.ZERO_DELETE -> pendingDelete === target
            InventoryModalPriority.USED_DELETE -> pendingUsedUpDelete === target
            else -> false
        }
    fun currentCountDecision(owner: Long): Boolean {
        val current = vm.physicalCountDialog.value
        return current != CountDialogState.Closed && current.owner == owner &&
            livePriority() == InventoryModalPriority.COUNT
    }

    // A retained old confirmation callback cannot act under the new journal.
    // A genuine higher-priority current decision may first preempt it; keep
    // all pre-existing decision behavior when the journal is already closed.
    fun journalAllowsExistingDecision(expected: InventoryModalPriority, target: ItemWithCategory): Boolean {
        fun currentDecision() = currentDeleteDecision(expected, target)
        if (!pickerAllowsExistingModal(::currentDecision)) return false
        if (journal.isClosed()) return true
        if (!currentDecision()) return false
        journal.preemptIfIneligible()
        return picker.isClosed() && journal.isClosed() && currentDecision() &&
            hierarchyScreenAllowsExistingModal(renderedEntry, hierarchyLive(), true)
    }

    fun openInboundIfClosed(id: Long?) {
        if (admitAction(HierarchyScreenAction.GLOBAL, requireOldGate = true)) onOpenInbound(id)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Keep the scrolling/header area separate from the fixed Add action.
        // The Scaffold already reserves the bottom navigation bar.
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            // Reserve most of the actual post-footer content height for stock rows.
            // Keep the header in composition through loading and filter changes;
            // a separate bounded scroll lets short-window users reach every field.
            val compactHeader = maxHeight < 480.dp
            val headerTitleHeight = 56.dp
            val headerScrollState = rememberScrollState()
            val headerDensity = LocalDensity.current
            var searchFocused by remember { mutableStateOf(false) }
            var searchControlHeightPx by remember { mutableStateOf(0) }
            // The scrollable header measures its contents without a vertical
            // maximum. Use the real measured search control, not a font-scale
            // multiplier; its height therefore does not depend on this cap.
            // Reserve two 48dp touch targets for stock space when feasible,
            // otherwise retain the previous proportional body allocation.
            val maxHeaderHeight = if (compactHeader) with(headerDensity) {
                val available = maxHeight.roundToPx().coerceAtLeast(0)
                val proportional = (maxHeight * 0.38f).roundToPx().coerceIn(0, available)
                val stockReserve = minOf(96.dp.roundToPx(), available - proportional)
                // Two pixels of rounding clearance, no font or label shrink.
                val measured = if (searchControlHeightPx > 0)
                    (searchControlHeightPx.toLong() + 2L).coerceAtMost(available.toLong()).toInt()
                else 0
                minOf(maxOf(proportional, measured), available - stockReserve).toDp()
            } else maxHeight
            // The same TextField keeps its composition and selection when the
            // available height changes (for example, when an IME opens).
            // On focus/compact-mode entry, reveal the search using the exact
            // title height. Do not reissue scrolling for keystrokes, layout
            // frames, or subsequent manual header scrolling.
            LaunchedEffect(compactHeader, searchFocused) {
                if (compactHeader && searchFocused) {
                    headerScrollState.scrollTo(with(headerDensity) { headerTitleHeight.roundToPx() })
                }
            }
            Column(Modifier.fillMaxSize()) {
            val header: @Composable () -> Unit = {
            // 标题栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(headerTitleHeight)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    I18n.s("库存", "Inventory"),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f)
                )
                if (state.inStockKinds > 0) {
                    Text(
                        I18n.s(
                            "${state.inStockKinds} 项有库存",
                            if (state.inStockKinds == 1) "1 in-stock entry"
                            else "${state.inStockKinds} in-stock entries"
                        ),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // 语言切换：库存页直接可切，不必绕到统计页
                Text(
                    if (I18n.lang == Lang.ZH) "EN" else "中文",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clickable { if (admitAction(HierarchyScreenAction.GLOBAL)) I18n.toggle() }
                        .padding(start = 10.dp, top = 6.dp, bottom = 6.dp, end = 2.dp)
                        .testTag("inventory.header.language")
                )
            }

            // 搜索
            OutlinedTextField(
                value = state.keyword,
                onValueChange = { if (admitAction(HierarchyScreenAction.SEARCH)) vm.setKeyword(it) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .heightIn(min = 52.dp)
                    .testTag("inventory.header.search")
                    .onSizeChanged { if (searchControlHeightPx != it.height) searchControlHeightPx = it.height }
                    .onFocusChanged { searchFocused = it.hasFocus },
                placeholder = {
                    Text(
                        I18n.s("名称/规格/完整条码", "Name/spec/full barcode"),
                        modifier = Modifier.fillMaxWidth(),
                        fontSize = 14.sp
                    )
                },
                leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (state.keyword.isNotEmpty()) {
                        IconButton(onClick = {
                            if (admitAction(HierarchyScreenAction.DISCRETE)) vm.setKeyword("")
                        }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Default.Close, I18n.s("清空", "Clear"), modifier = Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(20.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                )
            )

            Spacer(Modifier.height(8.dp))
            HierarchyPickerEntryButton(renderedEntry.displayed.hierarchySelection, pickerEntryEnabled) {
                renderedEntry.epoch?.let { epoch ->
                    picker.open(HierarchyPickerEntry(renderedEntry.displayed, epoch), ::canContinuePicker)
                }
            }

            // 一级分类 chips
            if (hierarchyShowsRootChips(state)) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .selectableGroup(),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item { Chip(I18n.s("全部", "All"), hierarchyAllSelected(renderedEntry.displayed)) {
                        if (admitAction(HierarchyScreenAction.DISCRETE)) vm.setCategory(null)
                    } }
                    items(renderedEntry.displayed.cats, key = { it.id }) { c: CategoryStat ->
                        Chip(CategoryNames.of(c.name), hierarchyRootSelected(renderedEntry.displayed, c.id)) {
                            if (admitAction(HierarchyScreenAction.DISCRETE)) vm.setCategory(c.id)
                        }
                    }
                }
            }

            // 提示条：临期优先于低库存
            if (state.expiringCount > 0 && !dismissExpiring) {
                HintBar(
                    text = I18n.s(
                        "${state.expiringCount} 件临期或已过期",
                        "${state.expiringCount} expiring or expired"
                    ),
                    tint = MaterialTheme.colorScheme.error,
                    onDismiss = { if (admitAction(HierarchyScreenAction.GLOBAL)) dismissExpiring = true }
                )
            } else if (state.lowCount > 0 && !dismissLow) {
                HintBar(
                    text = I18n.s(
                        "${state.lowCount} 件库存偏低",
                        "${state.lowCount} low on stock"
                    ),
                    tint = Color(0xFFE8940A),
                    onDismiss = { if (admitAction(HierarchyScreenAction.GLOBAL)) dismissLow = true }
                )
            }

            if (state.recent.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .padding(horizontal = 16.dp)
                        .horizontalScroll(rememberScrollState())
                        .testTag("inventory.header.recent"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(I18n.s("最近：", "Recent: "), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    state.recent.forEach { r ->
                        Text(
                            inventoryItemLabel(r),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .widthIn(max = 180.dp)
                                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
                                .clickable { openInboundIfClosed(r.id) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag("inventory.header.recent.${r.id}")
                        )
                    }
                }
            }

            }
            // One stable wrapper and one header call site across threshold
            // changes; only the layout/scroll modifier changes.
            val headerModifier = Modifier.fillMaxWidth().then(
                if (compactHeader) Modifier.heightIn(max = maxHeaderHeight)
                    .testTag("inventory.header.scroll").verticalScroll(headerScrollState)
                else Modifier
            )
            Column(headerModifier) { header() }

            val emptyPresentation = hierarchyEmptyPresentation(state)
            when {
                state.filterLoadFailed && state.hierarchySelection != null -> {
                    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(hierarchyInventoryFailureMessage(state.hierarchyFailure),
                            Modifier.fillMaxWidth().testTag("hierarchy-picker.inventory-error"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                        if (hierarchyFailureCanRetry(state)) TextButton(
                            onClick = { if (admitAction(HierarchyScreenAction.DISCRETE)) vm.refreshInventory() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("hierarchy-picker.inventory-retry")
                        ) {
                            Text(I18n.s("重试", "Retry"), Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                        }
                        TextButton(
                            onClick = { if (admitAction(HierarchyScreenAction.DISCRETE)) vm.setCategory(null) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("hierarchy-picker.inventory-clear")
                        ) {
                            Text(I18n.s("清除分类筛选", "Clear category filter"), Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                        }
                    }
                }
                state.filterLoadFailed -> {
                    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                I18n.s("无法读取当前筛选的库存。", "Could not load inventory for the current filter."),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            TextButton(onClick = { if (admitAction(HierarchyScreenAction.DISCRETE)) vm.refreshInventory() }) {
                                Text(I18n.s("重试", "Retry"))
                            }
                        }
                    }
                }
                state.loading || !state.ownsVisibleRows -> LoadingSkeleton()
                emptyPresentation == InventoryEmptyPresentation.FILTER_HINT -> {
                    Box(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                        Text(
                            I18n.s(
                                "没有可显示的商品。可调整搜索或分类。",
                                "No items to display. Try changing the search or category."
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }
                emptyPresentation == InventoryEmptyPresentation.FIRST_ITEM ->
                    EmptyState(I18n.s("还没有商品", "No items yet"), I18n.s("立即入库", "Add now")) { openInboundIfClosed(null) }
                else -> {
                    val listState = rememberLazyListState()
                    // Capture the exact rendered snapshot, not the delegated live state
                    // inside the asynchronous LazyColumn item content or its callback.
                    val displayed = renderedEntry.displayed
                    val displayedJournalEpoch = journalEpoch
                    val windowPresentation = inventoryWindowPresentation(displayed)
                    val windowEntryEnabled = priority == InventoryModalPriority.NONE &&
                        restockState === RestockDialogState.Closed && !inboundShowing && isInventoryShowing() &&
                        journalState === ItemJournalUiState.Closed && pickerState === HierarchyPickerState.Closed

                    // items 已按分类树排好序（一级→二级→三级），
                    // groupBy 保持插入顺序，嵌套两层即得到正确的两级分组。
                    val groups = remember(displayed.items) {
                        displayed.items.groupBy { it.catL1 ?: "" }
                            .mapValues { (_, rows) -> rows.groupBy { it.catL2 ?: "" } }
                    }

                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(start = 16.dp, end = 16.dp)
                                .testTag("inventory.stock.list"),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            // The dedicated Add footer is outside the list viewport.
                            // Only ordinary spacing is needed inside the list.
                            contentPadding = PaddingValues(top = 8.dp, bottom = 8.dp)
                        ) {
                            if (windowPresentation != InventoryWindowPresentation.HIDDEN) {
                                item(key = "inventory_window_status") {
                                    InventoryWindowStatus(
                                        presentation = windowPresentation,
                                        count = displayed.items.size,
                                        enabled = windowEntryEnabled,
                                        onMore = {
                                            windowEntry.requestMore(
                                                displayed, vm.inventory.value,
                                                inventoryVisibility.value(), canStartInventoryAction() &&
                                                    hierarchyScreenAllows(renderedEntry, hierarchyLive(), HierarchyScreenAction.DISCRETE),
                                                { exact -> if (picker.admitCompetingAction()) vm.showMoreInventory(exact) }
                                            )
                                        }
                                    )
                                }
                            }

                            groups.forEach { (rootName, subGroups) ->
                                val allRows = subGroups.values.flatten()
                                val rootId = allRows.firstOrNull()?.catL1Id
                                val rootCollapsed = rootId != null && rootId in displayed.collapsedRoots
                                val rootGroup = if (displayed.hierarchySelection != null)
                                    hierarchyScreenGroup(renderedEntry, allRows, rootId) else null

                                if (rootName.isNotEmpty()) {
                                    item(key = "h1_$rootName") {
                                        GroupHeader(
                                            title = CategoryNames.of(rootName),
                                            count = allRows.size,
                                            collapsed = rootCollapsed,
                                            level = 1,
                                            onToggle = { rootId?.let { if (admitGroup(renderedEntry, rootGroup)) vm.toggleGroup(it) } }
                                        )
                                    }
                                }

                                if (!rootCollapsed) {
                                    subGroups.forEach { (subName, rows) ->
                                        val subId = rows.firstOrNull()?.catL2Id
                                        val subCollapsed =
                                            subId != null && subId in displayed.collapsedRoots
                                        val subGroup = if (displayed.hierarchySelection != null && subId != null)
                                            hierarchyScreenGroup(renderedEntry, rows, rootId, subId) else null

                                        if (subName.isNotEmpty()) {
                                            item(key = subgroupHeaderKey(rootName, subName)) {
                                                GroupHeader(
                                                    title = CategoryNames.of(subName),
                                                    count = rows.size,
                                                    collapsed = subCollapsed,
                                                    level = 2,
                                                    onToggle = { subId?.let { if (admitGroup(renderedEntry, subGroup)) vm.toggleGroup(it) } }
                                                )
                                            }
                                        }

                                        if (!subCollapsed) {
                                            items(rows, key = { it.id }) { item ->
                                                val scopeRow = if (displayed.hierarchySelection != null)
                                                    hierarchyScreenRow(renderedEntry, item, JournalRowSource.ACTIVE) else null
                                                // 商品行跟着二级分类缩进。
                                                // 不缩进会让商品卡片与一级标题左对齐，
                                                // 看起来像是「属于整个数码配件」而不是「属于线材」，
                                                // 层级关系就断了。
                                                Column(
                                                    modifier = Modifier.fillMaxWidth().padding(start = 14.dp)
                                                ) {
                                                    ItemRowWithStepper(
                                                        item = item,
                                                        expiryAsOfMillis = expiryAsOfMillis,
                                                        onOpen = { if (admitRow(renderedEntry, scopeRow)) onOpenInbound(item.id) },
                                                        onMinus = { amount ->
                                                            if (admitRow(renderedEntry, scopeRow)) {
                                                                vm.adjustQty(item.id, -amount) { zero ->
                                                                    // This async result belongs to an already
                                                                    // committed authorized stock action.
                                                                    // Establish priority before cancelling Restock.
                                                                    pendingDelete = zero
                                                                    picker.preempt()
                                                                    restock.preempt()
                                                                    journal.preemptIfIneligible()
                                                                }
                                                            }
                                                        },
                                                        onPlus = {
                                                            val step = Constants.stepOfUnit(item.unit)
                                                            if (admitRow(renderedEntry, scopeRow)) vm.adjustQty(item.id, step)
                                                        },
                                                        countEnabled = countEntryEnabled && item.quantity.isFinite() && item.quantity >= 0.0,
                                                        onCount = { if (admitRow(renderedEntry, scopeRow)) vm.openPhysicalCount(scopeRow?.row ?: item) }
                                                    )
                                                    val journalEntry = journalEntryForRenderedRow(displayed, item, JournalRowSource.ACTIVE, displayedJournalEpoch)
                                                    ItemJournalEntryButton(item, journalEntryEnabled && journalEntry != null) {
                                                        journalEntry?.let {
                                                            if (admitRow(renderedEntry, scopeRow)) journal.open(it)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // 「已用完」分区：数量归零但用户选择保留的商品。
                            //
                            // 放在主列表之后，默认折叠。这样「保留记录」有了可见的落点，
                            // 又不把历史条目混进「现在有什么」的主视图。
                            if (displayed.usedUp.isNotEmpty()) {
                                inventoryRetainedOnlyFilterCount(displayed)?.let { count ->
                                    item(key = "usedup_filter_hint") {
                                        Text(
                                            I18n.s("本次读取没有匹配的在库商品。已用完记录匹配数：$count。",
                                                "This read found no in-stock matches. Retained used-up matches: $count."),
                                            modifier = Modifier.fillMaxWidth().testTag("inventory.used-up-only-hint"),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant, onTextLayout = {}
                                        )
                                    }
                                    if (!displayed.usedUpExpanded) {
                                        item(key = "usedup_filter_hint_expand") {
                                            Text(
                                                I18n.s("展开下方已用完分区查看。", "Expand Used up below to view."),
                                                modifier = Modifier.fillMaxWidth().testTag("inventory.used-up-only-expand-hint"),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant, onTextLayout = {}
                                            )
                                        }
                                    }
                                }
                                item(key = "usedup_header") {
                                    UsedUpHeader(
                                        count = displayed.usedUp.size,
                                        expanded = displayed.usedUpExpanded,
                                        onToggle = {
                                            if (picker.isClosed() && hierarchyScreenAllowsUsedUpHeader(renderedEntry, hierarchyLive()) &&
                                                picker.admitCompetingAction()) vm.toggleUsedUp()
                                        }
                                    )
                                }
                                if (displayed.usedUpExpanded) {
                                    items(displayed.usedUp, key = { "used_${it.id}" }) { item ->
                                        val scopeRow = if (displayed.hierarchySelection != null)
                                            hierarchyScreenRow(renderedEntry, item, JournalRowSource.USED_UP) else null
                                        Column(modifier = Modifier.fillMaxWidth().padding(start = 14.dp)) {
                                            UsedUpRow(
                                                item = item,
                                                onRestore = {
                                                    if (admitRow(renderedEntry, scopeRow)) vm.restoreUsedUp(item.id, item.name, USED_UP_ADD_QUANTITY)
                                                },
                                                onDelete = {
                                                    if (admitRow(renderedEntry, scopeRow)) pendingUsedUpDelete = scopeRow?.row ?: item
                                                },
                                                countEnabled = countEntryEnabled && item.quantity == 0.0,
                                                onCount = { if (admitRow(renderedEntry, scopeRow)) vm.openPhysicalCount(scopeRow?.row ?: item) }
                                            )
                                            val journalEntry = journalEntryForRenderedRow(displayed, item, JournalRowSource.USED_UP, displayedJournalEpoch)
                                            ItemJournalEntryButton(item, journalEntryEnabled && journalEntry != null) {
                                                journalEntry?.let {
                                                    if (admitRow(renderedEntry, scopeRow)) journal.open(it)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // 滚动指示条：贴在列表右缘，不占布局宽度。
                        //
                        // 上沿对齐「最近」栏下方，下沿对齐「库存 / 统计」TabBar 上沿，
                        // 且上下留同样的 10dp —— 不等距会让滑块看起来偏下、像是没到底。
                        // The indicator follows the actual list viewport, which ends
                        // above the separate Add footer; content spacing is not viewport size.
                        ScrollIndicator(
                            listState = listState,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 10.dp, bottom = 10.dp, end = 4.dp)
                        )
                    }
                }
            }
            }
        }

        InventoryReviewFooter(
            launchExpiryDecision = state.launchExpiryDecision,
            reviewEntryEnabled = reviewEntryEnabled,
            onRestock = { if (journal.isClosed() && admitAction(HierarchyScreenAction.GLOBAL)) restock.open() },
            onExpiry = { if (journal.isClosed() && admitAction(HierarchyScreenAction.GLOBAL)) restock.openExpiry() },
            onAdd = { openInboundIfClosed(null) }
        )
    }

    // Render exactly one modal. If a higher-priority async decision arrives
    // before the observer cancels Restock, hide Restock immediately and let
    // cancellation/invalidation finish before rendering the existing decision.
    if ((priority != InventoryModalPriority.NONE || inboundShowing) && restockState !== RestockDialogState.Closed) {
        LaunchedEffect(restock, priority, inboundShowing) {
            if (isInboundShowing() || inventoryModalPriority(
                    vm.physicalCountDialog.value != CountDialogState.Closed,
                    pendingDelete != null, pendingUsedUpDelete != null,
                    vm.inventory.value.expiredOnLaunch.isNotEmpty()
                ) != InventoryModalPriority.NONE) restock.preempt()
        }
    } else when (priority) {
        InventoryModalPriority.ZERO_DELETE -> pendingDelete?.let { target ->
            val name = inventoryItemLabel(target)
            AlertDialog(
                onDismissRequest = {
                    if (pickerAllowsExistingModal { currentDeleteDecision(InventoryModalPriority.ZERO_DELETE, target) }) pendingDelete = null
                },
                title = { Text(I18n.s("删除「$name」？", "Delete $name?"), fontSize = 16.sp, fontWeight = FontWeight.Medium) },
                text = {
                    Text(
                        I18n.s(
                            "数量已为 0。保留的商品归入「已用完」。\n是否删除该商品？\n\n",
                            "Quantity is 0. If kept, this item goes to Used up.\nDelete this item?\n\n"
                        ) +
                            I18n.s("删除后仍可在「统计 → 月度明细」的历史记录中查到它。", "It still appears in Stats -> Monthly details."),
                        fontSize = 13.sp
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (journalAllowsExistingDecision(InventoryModalPriority.ZERO_DELETE, target)) {
                            vm.deleteZeroItem(target.id, target.name)
                            pendingDelete = null
                        }
                    }) { Text(I18n.s("删除", "Delete"), color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = {
                        if (journalAllowsExistingDecision(InventoryModalPriority.ZERO_DELETE, target)) {
                            // 归零写入发生在 adjustQty 的 refreshInventory() 之后，
                            // 那一刻 usedUp 还查不到这条。保留记录必须再刷一次，
                            // 否则用户点了「保留」却看不到任何东西。
                            vm.refreshInventory()
                            pendingDelete = null
                        }
                    }) { Text(I18n.s("保留记录", "Keep record")) }
                }
            )
        }

        InventoryModalPriority.USED_DELETE -> pendingUsedUpDelete?.let { target ->
            val live = state.usedUp.firstOrNull { it.id == target.id }
            val available = state.ownsVisibleRows && sameUsedUpDeleteTarget(target, live)
            val name = inventoryItemLabel(target)
            AlertDialog(
                onDismissRequest = {
                    if (pickerAllowsExistingModal { currentDeleteDecision(InventoryModalPriority.USED_DELETE, target) }) pendingUsedUpDelete = null
                },
                title = { Text(I18n.s("删除「$name」？", "Delete $name?")) },
                text = {
                    Text(
                        if (available) I18n.s(
                            "要从「已用完」列表删除此商品吗？现有库存流水会保留。",
                            "Delete this item from the Used up list? Existing stock records are kept."
                        ) else I18n.s(
                            "此商品已变更或不再可见。请关闭此对话框并重新查看列表。",
                            "This item changed or is no longer visible. Close this dialog and check the list again."
                        )
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = available,
                        onClick = {
                            if (journalAllowsExistingDecision(InventoryModalPriority.USED_DELETE, target)) {
                                val current = vm.inventory.value
                                val latest = current.usedUp.firstOrNull { it.id == target.id }
                                if (current.ownsVisibleRows && sameUsedUpDeleteTarget(target, latest)) {
                                    pendingUsedUpDelete = null
                                    vm.deleteZeroItem(target.id, target.name)
                                }
                            }
                        }
                    ) { Text(I18n.s("删除", "Delete")) }
                },
                dismissButton = {
                    TextButton(onClick = {
                        if (pickerAllowsExistingModal { currentDeleteDecision(InventoryModalPriority.USED_DELETE, target) }) pendingUsedUpDelete = null
                    }) { Text(I18n.s("取消", "Cancel")) }
                }
            )
        }

        InventoryModalPriority.EXPIRED -> {
            val expired = state.expiredOnLaunch
            fun currentExpiredDecision() = livePriority() == InventoryModalPriority.EXPIRED &&
                vm.inventory.value.expiredOnLaunch === expired
            AlertDialog(
                onDismissRequest = { if (pickerAllowsExistingModal(::currentExpiredDecision)) vm.dismissExpiredDialog() },
                title = {
                    Text(I18n.s("有 ${expired.size} 件商品已过期", "${expired.size} items expired"), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        expired.forEach { it ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        it.name,
                                        fontSize = 14.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    if (it.categoryPath().isNotEmpty()) {
                                        Text(
                                            CategoryNames.ofPath(it.categoryPath()),
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Text(
                                    expiryPresentation(it.expiryAt, expiryAsOfMillis).label(),
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.error,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { if (pickerAllowsExistingModal(::currentExpiredDecision)) vm.dismissExpiredDialog() }) {
                        Text(I18n.s("知道了", "Got it"))
                    }
                }
            )
        }
        InventoryModalPriority.COUNT -> PhysicalCountDialog(
            state = countDialog,
            onEdit = { owner, text -> if (pickerAllowsExistingModal { currentCountDecision(owner) }) vm.editPhysicalCount(owner, text) },
            onConfirm = { expected -> if (pickerAllowsExistingModal { currentCountDecision(expected.owner) }) vm.confirmPhysicalCount(expected) },
            onRecheck = { expected -> if (pickerAllowsExistingModal { currentCountDecision(expected.owner) }) vm.recheckPhysicalCount(expected) },
            onRefresh = { expected -> if (pickerAllowsExistingModal { currentCountDecision(expected.owner) }) vm.refreshPhysicalCount(expected) },
            onClose = { owner -> if (pickerAllowsExistingModal { currentCountDecision(owner) }) vm.closePhysicalCount(owner) }
        )
        InventoryModalPriority.NONE -> when (restockState) {
            RestockDialogState.Closed -> {
                val owned = journalState as? ItemJournalUiState.Owned
                if (owned != null && journal.isRenderable(owned)) {
                    ItemJournalDialog(owned,
                        onReread = { expected ->
                            if (pickerAllowsExistingModal { journal.state.value === expected }) journal.reread(expected)
                        },
                        onClose = { request ->
                            if (pickerAllowsExistingModal {
                                (journal.state.value as? ItemJournalUiState.Owned)?.request === request
                            }) journal.close(request)
                        })
                } else if (journal.isClosed()) {
                    val picking = pickerState as? HierarchyPickerState.Owned
                    if (picking != null && picker.isRenderable(picking)) {
                        HierarchyPickerDialog(picking, isCurrent = picker::isRenderable,
                            onChoose = { picker.choose(it) }, onRetry = { picker.retry(it) },
                            onClear = { picker.clear(it) }, onClose = picker::close)
                    }
                }
            }
            is RestockDialogState.Loading, is RestockDialogState.Terminal -> RestockDialog(
                state = restockState,
                onRefresh = { expected -> if (pickerAllowsExistingModal { restock.state.value === expected }) restock.refresh(expected) },
                onClose = { owner -> if (pickerAllowsExistingModal {
                    (restock.state.value as? RestockDialogState.Owned)?.owner === owner
                }) restock.close(owner) }
            )
            is RestockDialogState.ExpiryLoading, is RestockDialogState.ExpiryTerminal -> ExpiryReviewDialog(
                state = restockState,
                onRefresh = { expected -> if (pickerAllowsExistingModal { restock.state.value === expected }) restock.refresh(expected) },
                onClose = { owner -> if (pickerAllowsExistingModal {
                    (restock.state.value as? RestockDialogState.Owned)?.owner === owner
                }) restock.close(owner) }
            )
        }
    }
}

/** Same production footer; pure inputs keep controlled-state geometry tests separate from startup IO. */
@Composable
internal fun InventoryReviewFooter(
    launchExpiryDecision: LaunchExpiryDecision,
    reviewEntryEnabled: Boolean,
    onRestock: () -> Unit,
    onExpiry: () -> Unit,
    onAdd: () -> Unit
) {
    val restockExpiryReason = when (launchExpiryDecision) {
        LaunchExpiryDecision.PENDING -> I18n.s("补货清单：正在检查过期商品，暂不可用。", "Restock needs: checking expired items; temporarily unavailable.")
        LaunchExpiryDecision.UNAVAILABLE -> I18n.s("补货清单：过期检查未完成，本次不可用。", "Restock needs: the expiry check did not complete; unavailable this session.")
        LaunchExpiryDecision.RESOLVED -> null
    }
    val restockLabel = when (launchExpiryDecision) {
        LaunchExpiryDecision.PENDING -> I18n.s("过期检查中", "Expiry check…")
        LaunchExpiryDecision.UNAVAILABLE -> I18n.s("过期检查失败", "Expiry failed")
        LaunchExpiryDecision.RESOLVED -> I18n.s("补货清单", "Restock")
    }
    val expiryReviewReason = when (launchExpiryDecision) {
        LaunchExpiryDecision.PENDING -> I18n.s("临期清单：正在检查过期商品，暂不可用。", "Expiry review: checking expired items; temporarily unavailable.")
        LaunchExpiryDecision.UNAVAILABLE -> I18n.s("临期清单：过期检查未完成，本次不可用。", "Expiry review: the startup expiry check did not complete; unavailable this session.")
        LaunchExpiryDecision.RESOLVED -> null
    }
    // Separate footer: at least 64dp, but allow the full-size localized label
    // to wrap/grow instead of clipping at larger system font scales.
    // The weighted list above yields space; Add remains 56dp at end16.
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            val expiryLabel = I18n.s("临期", "Expiry")
            val restockEntry: @Composable (Modifier, Dp) -> Unit = { modifier, padding ->
                TextButton(
                    modifier = modifier.heightIn(min = 48.dp).testTag("restock.open")
                        .semantics { restockExpiryReason?.let { stateDescription = it } },
                    enabled = reviewEntryEnabled,
                    onClick = onRestock,
                    contentPadding = PaddingValues(horizontal = padding, vertical = 4.dp)
                ) {
                    Text(restockLabel, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                }
            }
            val expiryEntry: @Composable (Modifier, Dp) -> Unit = { modifier, padding ->
                TextButton(
                    modifier = modifier.heightIn(min = 48.dp).testTag("expiry.review.open")
                        .semantics { expiryReviewReason?.let { stateDescription = it } },
                    enabled = reviewEntryEnabled,
                    onClick = onExpiry,
                    contentPadding = PaddingValues(horizontal = padding, vertical = 4.dp)
                ) {
                    Text(expiryLabel, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                }
            }
            // At resolved state, use the actual label text metrics rather than
            // a font-scale cutoff that stacks both targets even when they fit.
            // Restock and Expiry keep full-size labelLarge text, no maxLines,
            // ellipsis, or shrink in the actual controls. Narrow/unknown fits
            // and startup decision labels retain the full-width stacked fallback.
            val density = LocalDensity.current
            val measurer = rememberTextMeasurer()
            val labelStyle = MaterialTheme.typography.labelLarge
            val sharedPadding = 4.dp
            val gap = 4.dp
            val rowWidths = if (maxWidth >= 220.dp && constraints.hasBoundedWidth &&
                launchExpiryDecision == LaunchExpiryDecision.RESOLVED) {
                val r = measurer.measure(AnnotatedString(restockLabel), style = labelStyle,
                    softWrap = false, maxLines = 1)
                val e = measurer.measure(AnnotatedString(expiryLabel), style = labelStyle,
                    softWrap = false, maxLines = 1)
                if (r.hasVisualOverflow || e.hasVisualOverflow || r.lineCount != 1 || e.lineCount != 1) null
                else with(density) {
                    planInventoryReviewFooterRow(
                        availablePx = constraints.maxWidth,
                        restockTextPx = r.size.width,
                        expiryTextPx = e.size.width,
                        minButtonPx = 64.dp.roundToPx(),
                        totalPaddingPx = 2 * sharedPadding.roundToPx(),
                        gapPx = gap.roundToPx(),
                        slackPx = 2.dp.roundToPx()
                    )
                }
            } else null
            if (rowWidths != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    restockEntry(Modifier.width(with(density) { rowWidths.restockPx.toDp() }), sharedPadding)
                    expiryEntry(Modifier.width(with(density) { rowWidths.expiryPx.toDp() }), sharedPadding)
                }
            } else {
                Column(Modifier.fillMaxWidth()) {
                    restockEntry(Modifier.fillMaxWidth(), 8.dp)
                    expiryEntry(Modifier.fillMaxWidth(), 8.dp)
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(56.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape)
                .clickable { onAdd() }
                .testTag("inventory.footer.add"),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.Add, I18n.s("入库", "Add Stock"), tint = Color.White, modifier = Modifier.size(28.dp))
        }
    }
}

private fun inventoryItemLabel(item: ItemWithCategory): String {
    val spec = item.spec.trim()
    return if (spec.isEmpty()) item.name else I18n.s(
        "${item.name}（$spec）", "${item.name} ($spec)"
    )
}

private fun sameUsedUpDeleteTarget(target: ItemWithCategory, live: ItemWithCategory?): Boolean =
    live != null && live.id == target.id && live.name == target.name && live.spec == target.spec &&
        live.categoryId == target.categoryId && live.quantity == target.quantity &&
        live.quantity <= 0.0 && live.updatedAt == target.updatedAt

@Composable
private fun HintBar(text: String, tint: Color, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .background(tint.copy(alpha = 0.10f), RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, fontSize = 13.sp, color = tint, modifier = Modifier.weight(1f))
        Text(
            "✕", fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clickable { onDismiss() }.padding(4.dp)
                .testTag("inventory.header.hint.dismiss")
        )
    }
}

/**
 * Active stock row: preserve action admission at the caller, but use the exact
 * inner width and scaled text metrics to keep identity and actions legible.
 */
@Composable
private fun ItemRowWithStepper(
    item: ItemWithCategory,
    expiryAsOfMillis: Long,
    onOpen: () -> Unit,
    onMinus: (Double) -> Unit,
    onPlus: () -> Unit,
    countEnabled: Boolean,
    onCount: () -> Unit
) {
    val isLow = item.lowThreshold > 0 && item.quantity <= item.lowThreshold
    val removal = planQuickStockRemoval(item.quantity, Constants.stepOfUnit(item.unit))
    val partialAmount = removal?.takeIf { it.isPartialStep }?.amount?.let(::fmtQty)
    val expiry = expiryPresentation(item.expiryAt, expiryAsOfMillis)
    val minusLabel = partialAmount?.let { "−$it" } ?: "−"
    val amountLabel = "${fmtQty(item.quantity)} ${UnitNames.of(item.unit)}"
    val countLabel = I18n.s("盘点", "Count")
    val lowLabel = I18n.s("偏低", "Low")
    val categoryPath = listOfNotNull(item.catL1, item.catL2, item.catL3)
        .joinToString(" · ") { CategoryNames.of(it) }

    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp)
    ) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val baseStyle = androidx.compose.material3.LocalTextStyle.current
        fun width(text: String, size: Int, weight: FontWeight? = null): Int? {
            if (text.isEmpty()) return 0
            val result = measurer.measure(
                AnnotatedString(text),
                style = baseStyle.copy(fontSize = size.sp, fontWeight = weight ?: baseStyle.fontWeight),
                softWrap = false,
                maxLines = 1
            )
            return result.size.width.takeIf { !result.hasVisualOverflow && result.lineCount == 1 }
        }
        // Intrinsic measurements use current Density (including nonlinear
        // font scaling). Unknown widths conservatively select stacked controls.
        val identityWidths = listOf(
            width(item.name, 16), width(item.spec, 12), width(categoryPath, 11),
            width(if (isLow) lowLabel else "", 10),
            width(expiry.label(), 10, FontWeight.Medium)?.let {
                if (expiry.status == ExpiryStatus.NONE) it
                else it + with(density) { 10.dp.roundToPx() }
            }
        )
        val countWidths = listOf(width(amountLabel, 17, FontWeight.Medium), width(countLabel, 11))
        val plan = with(density) {
            planActiveStockRow(
                availablePx = constraints.maxWidth.takeIf { constraints.hasBoundedWidth },
                identityPx = identityWidths.takeIf { values -> values.all { it != null } }?.filterNotNull()?.maxOrNull(),
                minusTextPx = width(minusLabel, if (partialAmount != null) 12 else 19),
                countTextPx = countWidths.takeIf { values -> values.all { it != null } }?.filterNotNull()?.maxOrNull(),
                plusTextPx = width("＋", 19),
                minTargetPx = 48.dp.roundToPx(),
                paddingPx = 8.dp.roundToPx(),
                gapPx = 4.dp.roundToPx(),
                slackPx = 2.dp.roundToPx()
            )
        }
        val identity: @Composable (Modifier) -> Unit = { modifier ->
            Column(
                modifier = modifier.heightIn(min = 48.dp).clickable { onOpen() }
                    .testTag("active-stock.identity.${item.id}"),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(item.name, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("active-stock.name.${item.id}"))
                if (categoryPath.isNotEmpty()) {
                    Text(categoryPath, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("active-stock.category.${item.id}"))
                }
                if (item.spec.isNotEmpty()) {
                    Text(item.spec, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("active-stock.spec.${item.id}"))
                }
                if (expiry.status != ExpiryStatus.NONE) {
                    ExpiryBadge(expiry, compact = true, modifier = Modifier.testTag("active-stock.expiry.${item.id}"))
                }
                if (isLow) Text(lowLabel, fontSize = 10.sp, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("active-stock.low.${item.id}"))
            }
        }
        val minus: @Composable (Modifier) -> Unit = { modifier ->
            StepCircle(
                minusLabel,
                accessibleLabel = stockStepAccessibilityLabel(
                    item.name, item.spec, adding = false, lang = I18n.lang,
                    removalAmount = partialAmount?.let { "$it ${UnitNames.of(item.unit)}" }
                ),
                enabled = removal != null,
                onClick = { removal?.let { onMinus(it.amount) } },
                compactAmount = partialAmount != null,
                modifier = modifier.testTag("active-stock.minus.${item.id}")
            )
        }
        val count: @Composable (Modifier) -> Unit = { modifier ->
            CountQuantityButton(
                item = item,
                display = amountLabel,
                enabled = countEnabled,
                onClick = onCount,
                tint = if (isLow) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                activeModifier = modifier
            )
        }
        val plus: @Composable (Modifier) -> Unit = { modifier ->
            StepCircle(
                "＋",
                accessibleLabel = stockStepAccessibilityLabel(item.name, item.spec, adding = true, lang = I18n.lang),
                enabled = true,
                onClick = onPlus,
                modifier = modifier.testTag("active-stock.plus.${item.id}")
            )
        }
        val actions: @Composable () -> Unit = {
            if (plan.layout == ActiveStockRowLayout.STACKED) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    minus(Modifier.fillMaxWidth())
                    count(Modifier.fillMaxWidth())
                    plus(Modifier.fillMaxWidth())
                }
            } else {
                val px = checkNotNull(plan.widths)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    minus(Modifier.width(with(density) { px.minus.toDp() }))
                    count(Modifier.width(with(density) { px.count.toDp() }))
                    plus(Modifier.width(with(density) { px.plus.toDp() }))
                }
            }
        }
        if (plan.layout == ActiveStockRowLayout.NORMAL) {
            Row(Modifier.fillMaxWidth().heightIn(min = 72.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                identity(Modifier.weight(1f))
                actions()
            }
        } else {
            Column(
                Modifier.fillMaxWidth().testTag("active-stock.layout.${item.id}.${plan.layout.name}"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                identity(Modifier.fillMaxWidth())
                actions()
            }
        }
    }
}

/** Explicit count area, separate from relative minus/plus and existing restore/delete.
 * At least 48dp actual target; visible label plus full accessible item/quantity. */
@Composable
private fun CountQuantityButton(
    item: ItemWithCategory,
    display: String,
    enabled: Boolean,
    onClick: () -> Unit,
    tint: Color,
    fullWidth: Boolean = false,
    activeModifier: Modifier? = null
) {
    val target = inventoryItemLabel(item)
    val recorded = "${fmtQty(item.quantity)} ${UnitNames.of(item.unit)}"
    val accessible = if (enabled) I18n.s(
        "实盘盘点：$target，账面数量 $recorded",
        "Count physical stock: $target, recorded $recorded"
    ) else I18n.s("实盘盘点暂不可用：$target", "Physical count unavailable: $target")
    Column(
        modifier = (activeModifier ?: if (fullWidth) Modifier.fillMaxWidth().widthIn(min = 48.dp)
            else Modifier.widthIn(min = 48.dp, max = 86.dp))
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(6.dp))
            .testTag("physical-count.entry.${item.id}")
            .semantics { contentDescription = accessible }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            display, fontSize = 17.sp, fontWeight = FontWeight.Medium,
            color = tint,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = (if (activeModifier != null) Modifier.testTag("active-stock.amount.${item.id}") else Modifier).clearAndSetSemantics {}
        )
        Text(
            I18n.s("盘点", "Count"), fontSize = 11.sp,
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = (if (activeModifier != null) Modifier.testTag("active-stock.count-label.${item.id}") else Modifier).clearAndSetSemantics {}
        )
    }
}

/**
 * 分类路径行。
 * 用「·」而不是「/」，因为斜杠在中文语境里容易被读成「或者」。
 * 层级用字号和颜色递减表达：一级最淡、三级最实。
 *
 * 每个 Text 必须显式 maxLines = 1：Row 内的 Text 默认可以任意换行，
 * 英文分类名（如 Digital Accessories · Cables · Data Cable）比中文长得多，
 * 不加约束时每个词会被挤成竖排，整行变成一堆碎字。
 */
@Composable
private fun CategoryPathLine(item: ItemWithCategory) {
    val l1 = item.catL1
    val l2 = item.catL2
    val l3 = item.catL3
    if (l1 == null) return

    Row(verticalAlignment = Alignment.CenterVertically) {
        if (l3 != null) {
            Text(
                CategoryNames.of(l1), fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Text(" · ", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), maxLines = 1)
            Text(
                CategoryNames.of(l2 ?: ""), fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Text(" · ", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), maxLines = 1)
            Text(
                CategoryNames.of(l3),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        } else if (l2 != null) {
            Text(
                CategoryNames.of(l1), fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Text(" · ", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), maxLines = 1)
            Text(
                CategoryNames.of(l2),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        } else {
            Text(
                CategoryNames.of(l1), fontSize = 11.sp,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
    }
}

/** 保质期徽标：文字而非图标，因为「还剩 3 天」比任何图标都直接 */
private fun ExpiryPresentation.label(): String = when (status) {
    ExpiryStatus.NONE -> ""
    ExpiryStatus.EXPIRED -> if (wholeDays == 0) {
        I18n.s("已过期不到 1 天", "Expired <1d")
    } else {
        I18n.s("已过期 ${wholeDays} 天", "Expired ${wholeDays}d")
    }
    else -> I18n.s("剩 ${wholeDays} 天", "${wholeDays}d left")
}

@Composable
private fun ExpiryBadge(expiry: ExpiryPresentation, compact: Boolean = false, modifier: Modifier = Modifier) {
    val text = expiry.label()
    val (fg, bg) = when (expiry.status) {
        ExpiryStatus.EXPIRED, ExpiryStatus.URGENT -> Color(0xFFD32F2F) to Color(0x1FD32F2F)
        ExpiryStatus.SOON -> Color(0xFFE8940A) to Color(0x1FE8940A)
        ExpiryStatus.NEAR -> Color(0xFF8A9A2B) to Color(0x1F8A9A2B)
        ExpiryStatus.NORMAL -> MaterialTheme.colorScheme.onSurfaceVariant to
            MaterialTheme.colorScheme.surfaceVariant
        ExpiryStatus.NONE -> Color.Transparent to Color.Transparent
    }
    if (text.isEmpty()) return

    Text(
        text,
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
        color = fg,
        maxLines = if (compact) Int.MAX_VALUE else 1,
        modifier = modifier
            .background(bg, RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 2.dp)
    )
}

@Composable
private fun StepCircle(
    label: String,
    accessibleLabel: String,
    enabled: Boolean,
    onClick: () -> Unit,
    compactAmount: Boolean = false,
    modifier: Modifier = Modifier
) {
    // Keep the familiar circle, but the single real click target reserves its
    // own 48dp layout space rather than expanding into a neighbor's target.
    Box(
        modifier = modifier.widthIn(min = 48.dp).heightIn(min = 48.dp)
            .semantics { contentDescription = accessibleLabel }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier.widthIn(min = 38.dp).heightIn(min = 38.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                label,
                modifier = Modifier.clearAndSetSemantics {},
                fontSize = if (compactAmount) 12.sp else 19.sp,
                color = if (enabled) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun Chip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
            .selectable(selected = active, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            fontSize = 13.sp,
            color = if (active) Color.White else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun LoadingSkeleton() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        repeat(3) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(84.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface)
            )
        }
    }
}

/**
 * 分类分组头，支持两级。
 *
 * 整行可点（不只是箭头），因为用户的意图是「收起这一类」，
 * 强迫他们精确点中 24dp 的箭头是无谓的门槛。
 *
 * 两级用视觉区分而不是加缩进：一级用实底、二级用浅底 + 左侧色条。
 * 缩进会让二级标题看起来像商品行，反而混淆层级。
 *
 * 二级原本是 alpha 0.25 底色配灰字，实测对比度只有一级的一半，
 * 在长列表里会被当成普通分隔线而完全被忽略（用户反馈「线材不显眼」）。
 * 现在二级加一条主色竖条作为锚点，文字提到 onSurface，
 * 底色提到 0.35 —— 仍是「次级」，但不会再被跳过。
 */
@Composable
private fun GroupHeader(
    title: String,
    count: Int,
    collapsed: Boolean,
    level: Int,
    onToggle: () -> Unit
) {
    val isL1 = level == 1
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (isL1) 44.dp else 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (isL1) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
            )
            .clickable { onToggle() }
            .padding(start = if (isL1) 12.dp else 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 二级：左侧主色竖条，作为「这是一层分类」的视觉锚点
        if (!isL1) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(16.dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.85f))
            )
            Spacer(Modifier.width(8.dp))
        }

        // 箭头：折叠时指向右，展开时指向下。旋转而非换图标，过渡更连贯
        val rotation by animateFloatAsState(
            targetValue = if (collapsed) -90f else 0f,
            animationSpec = tween(180),
            label = "groupArrow"
        )
        Icon(
            Icons.Default.KeyboardArrowDown,
            contentDescription = if (collapsed) {
                I18n.s("展开 $title", "Expand $title")
            } else {
                I18n.s("折叠 $title", "Collapse $title")
            },
            tint = if (isL1) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
            modifier = Modifier
                .size(if (isL1) 20.dp else 18.dp)
                .rotate(rotation)
        )

        Spacer(Modifier.width(if (isL1) 6.dp else 5.dp))

        Text(
            I18n.s("$title · $count 种", "$title · $count"),
            fontSize = if (isL1) 13.sp else 12.sp,
            fontWeight = if (isL1) FontWeight.Medium else FontWeight.Medium,
            color = if (isL1) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )

        if (collapsed) {
            Text(
                I18n.s("已折叠", "collapsed"),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}


/**
 * 「已用完」分区头。
 *
 * 与分类分组头刻意区分：底色更淡、右侧标注「仅保留记录」，
 * 表示「这不是在库商品」。用户扫视时不应把它误认成又一个分类。
 */
@Composable
private fun UsedUpHeader(
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f))
            .clickable(role = Role.Button) { onToggle() }
            .testTag("used-up.header")
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val rotation by animateFloatAsState(
            targetValue = if (expanded) 0f else -90f,
            animationSpec = tween(180),
            label = "usedUpArrow"
        )
        Icon(
            Icons.Default.KeyboardArrowDown,
            contentDescription = if (expanded) {
                I18n.s("收起已用完", "Collapse used-up")
            } else {
                I18n.s("展开已用完", "Expand used-up")
            },
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .size(20.dp)
                .rotate(rotation)
        )
        Spacer(Modifier.width(6.dp))
        // One wrapping column keeps both labels readable at narrow widths and
        // large fonts; the entire header remains the existing single action.
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                I18n.s("已用完 · $count 种", "Used up · $count"),
                modifier = Modifier.fillMaxWidth(),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                onTextLayout = {}
            )
            Text(
                I18n.s("仅保留记录", "Records only"),
                modifier = Modifier.fillMaxWidth(),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                onTextLayout = {}
            )
        }
    }
}

/**
 * 「已用完」商品行。
 *
 * 与在库商品行的差别：
 *   - 数量显示 0，没有普通加减按钮；有效的零库存可显式实盘
 *   - 「恢复 / 删除」仍保留原有行为，实盘不是普通入库，也不触发删除
 *   - 名称与底色都压暗，视觉上退到次级，不与在库商品抢注意力
 */
@Composable
private fun UsedUpRow(
    item: ItemWithCategory,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
    countEnabled: Boolean,
    onCount: () -> Unit
) {
    val spec = item.spec.trim()
    val target = if (spec.isEmpty()) item.name else "${item.name} ($spec)"
    val addAmount = "${fmtQty(USED_UP_ADD_QUANTITY)} ${UnitNames.of(item.unit)}"
    // Width is the actual inner card constraint, after the original
    // horizontal padding exactly once (not the screen-width estimate).
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .testTag("used-up.card.${item.id}")
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
            .padding(start = 14.dp, end = 10.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        val layout = usedUpResponsiveLayout(maxWidth.value, LocalDensity.current.fontScale)
        if (layout == UsedUpResponsiveLayout.NORMAL) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                UsedUpItemIdentity(item, spec, compact = false, modifier = Modifier.weight(1f))
                CountQuantityButton(
                    item = item, display = "0", enabled = countEnabled,
                    onClick = onCount, tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(4.dp))
                UsedUpRestoreButton(addAmount, target, onRestore, compact = false)
                UsedUpDeleteButton(target, onDelete, compact = false)
            }
        } else {
            // Keep the item identity in its own full-width line so name,
            // specification and category cannot be squeezed by the actions.
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                UsedUpItemIdentity(item, spec, compact = true, modifier = Modifier.fillMaxWidth())
                if (layout == UsedUpResponsiveLayout.STACKED) {
                    CountQuantityButton(
                        item = item, display = "0", enabled = countEnabled,
                        onClick = onCount, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        fullWidth = true
                    )
                    UsedUpRestoreButton(addAmount, target, onRestore, compact = true)
                    UsedUpDeleteButton(target, onDelete, compact = true)
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CountQuantityButton(
                            item = item, display = "0", enabled = countEnabled,
                            onClick = onCount, tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            UsedUpRestoreButton(addAmount, target, onRestore, compact = true)
                            UsedUpDeleteButton(target, onDelete, compact = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UsedUpItemIdentity(
    item: ItemWithCategory,
    spec: String,
    compact: Boolean,
    modifier: Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            item.name,
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
            maxLines = if (compact) Int.MAX_VALUE else 1,
            overflow = if (compact) TextOverflow.Clip else TextOverflow.Ellipsis
        )
        if (spec.isNotEmpty()) {
            Text(
                spec,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (compact) Int.MAX_VALUE else 1,
                overflow = if (compact) TextOverflow.Clip else TextOverflow.Ellipsis
            )
        }
        if (compact) {
            // The normal weighted single-line category layout remains intact.
            // For compact cards a single localized path can wrap naturally.
            if (item.catL1 != null) {
                val path = listOfNotNull(item.catL1, item.catL2, item.catL3)
                    .joinToString(" · ") { CategoryNames.of(it) }
                Text(path, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            CategoryPathLine(item)
        }
    }
}

@Composable
private fun UsedUpRestoreButton(addAmount: String, target: String, onRestore: () -> Unit, compact: Boolean) {
    TextButton(
        onClick = onRestore,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = if (compact) 6.dp else 0.dp),
        modifier = (if (compact) Modifier.fillMaxWidth().heightIn(min = 48.dp)
            else Modifier.height(32.dp)).semantics {
            contentDescription = I18n.s("入库 $addAmount：$target", "Add $addAmount: $target")
        }
    ) {
        Text(
            I18n.s("入库 $addAmount", "Add $addAmount"),
            modifier = if (compact) Modifier else Modifier.widthIn(max = 112.dp),
            maxLines = if (compact) Int.MAX_VALUE else 1,
            overflow = if (compact) TextOverflow.Clip else TextOverflow.Ellipsis,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun UsedUpDeleteButton(target: String, onDelete: () -> Unit, compact: Boolean) {
    TextButton(
        onClick = onDelete,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = if (compact) 6.dp else 0.dp),
        modifier = (if (compact) Modifier.fillMaxWidth().heightIn(min = 48.dp)
            else Modifier.height(32.dp)).semantics {
            contentDescription = I18n.s("删除已用完商品：$target", "Delete used-up item: $target")
        }
    ) {
        Text(
            I18n.s("删除", "Delete"),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.error
        )
    }
}
