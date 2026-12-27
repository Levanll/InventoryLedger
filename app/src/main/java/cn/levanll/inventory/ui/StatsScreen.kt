package cn.levanll.inventory.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.RecordNotes
import cn.levanll.inventory.i18n.UnitNames
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.domain.DetailRow
import cn.levanll.inventory.domain.MonthItemRow
import cn.levanll.inventory.domain.PhysicalCountAudit
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.domain.YearMonth
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 月度统计（「统计」页）
 *
 * 两个视角，共用月份选择器：
 *   1. 月度库存量：这个月进、出、净变化、月末结存
 *   2. 月度出库：按记录的出库量倒序（非净消耗）
 *
 * 都支持下钻到单商品流水。
 */
@Composable
fun StatsScreen(vm: MainViewModel, isStatsShowing: () -> Boolean = { true }) {
    // Capture the exact overview rendered now, not a late delegated getter.
    val s = vm.statsState.collectAsState().value
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val detailOwner = remember(vm, lifecycle) { Any() }
    var screenAttached by remember(vm, lifecycle) { mutableStateOf(false) }
    var overviewEpoch by remember(vm, lifecycle) { mutableStateOf(Any()) }
    DisposableEffect(vm, detailOwner, lifecycle) {
        screenAttached = true
        vm.attachStatsDetail(detailOwner) { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        val observer = LifecycleEventObserver { _, _ ->
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                overviewEpoch = Any()
                vm.preemptStatsDetail(detailOwner)
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            screenAttached = false
            overviewEpoch = Any()
            lifecycle.removeObserver(observer)
            vm.detachStatsDetail(detailOwner)
        }
    }
    var showMonthPicker by remember { mutableStateOf(false) }
    var showCatManage by remember { mutableStateOf(false) }
    var settingsOwner by remember(vm, lifecycle) { mutableStateOf<Any?>(null) }
    val visibleSettings = settingsOwner
    val displayedEpoch = overviewEpoch
    fun statsCurrent(): Boolean = screenAttached && isStatsShowing() &&
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    fun overviewCurrent(): Boolean = statsCurrent() && overviewEpoch === displayedEpoch &&
        settingsOwner == null && !showCatManage && !showMonthPicker &&
        vm.statsState.value.detail is StatsDetailPhase.Closed

    if (visibleSettings != null) {
        SettingsScreen(
            vm = vm,
            parentIdentity = visibleSettings,
            isSettingsCurrent = { screenAttached && isStatsShowing() && settingsOwner === visibleSettings },
            onClose = {
                if (settingsOwner === visibleSettings && screenAttached && isStatsShowing()) {
                    overviewEpoch = Any()
                    settingsOwner = null
                }
            }
        )
        return
    }

    if (showCatManage) {
        CategoryManageScreen(vm = vm, onClose = { showCatManage = false })
        return
    }

    // 下钻页优先
    val detail = s.detail
    if (detail is StatsDetailPhase.Open) {
        DetailScreen(
            detail = detail,
            onBack = { vm.closeDetail(detailOwner, detail.request) },
            onRetry = { failed -> vm.retryStatsDetail(detailOwner, failed) }
        )
        return
    }

    val currentMonth = YearMonth.now()
    Column(modifier = Modifier.fillMaxSize()) {
        // 标题
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                I18n.s("统计", "Stats"),
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f)
            )
            Text(
                if (I18n.lang == Lang.ZH) "EN" else "中文",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable { if (overviewCurrent()) I18n.toggle() }
                    .padding(8.dp)
            )
            Text(
                I18n.s("分类管理", "Category management"),
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable {
                        if (!overviewCurrent() || vm.statsState.value !== s) return@clickable
                        vm.preemptStatsDetail(detailOwner)
                        if (!overviewCurrent()) return@clickable
                        vm.loadCategoryManage()
                        if (overviewCurrent()) showCatManage = true
                    }
                    .padding(8.dp)
            )
            val settingsLabel = I18n.s("设置", "Settings")
            Text(
                "⋯",
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .semantics { contentDescription = settingsLabel }
                    .clickable(role = Role.Button) {
                        if (!overviewCurrent() || vm.statsState.value !== s) return@clickable
                        val oldDetail = s.detail
                        val parent = Any()
                        val admission = Any()
                        overviewEpoch = admission
                        settingsOwner = parent
                        // The parent publication or visibility predicate may
                        // reenter. Never preempt a replaced detail or Settings owner.
                        if (ownsRemovedSettingsTransition(admission, parent, oldDetail,
                                { overviewEpoch }, { settingsOwner }, { vm.statsState.value.detail }, ::statsCurrent)) {
                            vm.preemptStatsDetail(detailOwner)
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }

        // Tab 切换
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(4.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            StatsTabItem(I18n.s("月度库存量", "Monthly stock"), s.tab == StatsTab.INVENTORY, Modifier.weight(1f)) {
                if (overviewCurrent()) vm.setStatsTab(StatsTab.INVENTORY)
            }
            StatsTabItem(I18n.s("月度出库", "Monthly outbound"), s.tab == StatsTab.CONSUMPTION, Modifier.weight(1f)) {
                if (overviewCurrent()) vm.setStatsTab(StatsTab.CONSUMPTION)
            }
        }

        Spacer(Modifier.height(12.dp))

        // 月份切换
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.KeyboardArrowLeft, I18n.s("上月", "Previous month"),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .size(36.dp)
                    .clickable { if (overviewCurrent()) vm.prevMonth() }
                    .padding(4.dp)
            )
            Text(
                s.month.label(),
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .weight(1f)
                    .clickable { if (overviewCurrent()) showMonthPicker = true }
            )
            val canNext = s.month.next() <= currentMonth
            Icon(
                Icons.Default.KeyboardArrowRight, I18n.s("下月", "Next month"),
                tint = if (canNext) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(36.dp)
                    .clickable(enabled = canNext) { if (overviewCurrent()) vm.nextMonth() }
                    .padding(4.dp)
            )
        }

        Spacer(Modifier.height(8.dp))

        if (s.loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Column
        }

        if (s.overviewLoadFailed) {
            Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        I18n.s("无法读取所选月份的统计。", "Could not load statistics for the selected month."),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    TextButton(onClick = { if (overviewCurrent()) vm.retryStatsOverview() }) {
                        Text(I18n.s("重试", "Retry"))
                    }
                }
            }
            return@Column
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                OverviewCard(s, onOpenAll = { if (overviewCurrent()) vm.openMonthDetails(detailOwner, s) })
            }

            if (s.rows.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            if (s.tab == StatsTab.INVENTORY) {
                                I18n.s("所选月份暂无库存变动", "No stock movements for the selected month")
                            } else {
                                I18n.s("所选月份暂无出库记录", "No stock removals for the selected month")
                            },
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            when {
                                s.month != currentMonth ->
                                    I18n.s("可在上方切换月份。", "Choose another month above.")
                                s.tab == StatsTab.CONSUMPTION ->
                                    I18n.s("在库存页点「−」可记录出库。", "Use − on the Inventory tab to record stock removal.")
                                else ->
                                    I18n.s("可入库，或在库存页调整数量。", "Add stock or adjust quantities on the Inventory tab.")
                            },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(
                    s.rows,
                    key = { "${it.itemId}_${s.month.year}_${s.month.month}_${s.tab}" }
                ) { r ->
                    MonthRow(r, s.tab) { if (overviewCurrent()) vm.openItemDetail(detailOwner, s, r.itemId) }
                }
            }
        }
    }

    if (showMonthPicker) {
        MonthPickerDialog(
            months = s.availableMonths,
            current = s.month,
            onPick = {
                if (settingsOwner == null && statsCurrent() && overviewEpoch === displayedEpoch && showMonthPicker) {
                    showMonthPicker = false
                    vm.setMonth(it)
                }
            },
            onDismiss = { if (settingsOwner == null && overviewEpoch === displayedEpoch) showMonthPicker = false }
        )
    }
}

@Composable
private fun StatsTabItem(label: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent)
            .selectable(selected = active, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            fontSize = 13.sp,
            color = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun OverviewCard(s: StatsUiState, onOpenAll: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceAround
        ) {
            if (s.tab == StatsTab.INVENTORY) {
                StatCell("${s.overview.inCount}", I18n.s("入库笔数", "Inbound records"), MaterialTheme.colorScheme.primary)
                StatCell("${s.overview.outCount}", I18n.s("出库笔数", "Outbound records"), MaterialTheme.colorScheme.error)
                StatCell("${s.overview.activeItems}", I18n.s("涉及品种", "Item types"), MaterialTheme.colorScheme.onSurface)
            } else {
                StatCell("${s.overview.outCount}", I18n.s("出库笔数", "Outbound records"), MaterialTheme.colorScheme.error)
                StatCell(
                    s.outboundRecordMoMPercent?.let { p ->
                        when {
                            p > 0 -> "↑${fmtQty(p)}%"
                            p < 0 -> "↓${fmtQty(-p)}%"
                            else -> "0%"
                        }
                    } ?: "—",
                    I18n.s("出库笔数较上月", "Records vs last month"),
                    MaterialTheme.colorScheme.onSurface
                )
                StatCell("${s.overview.usedItems}", I18n.s("出库品种", "Outbound item types"), MaterialTheme.colorScheme.onSurface)
            }
        }
        if (s.tab == StatsTab.CONSUMPTION) {
            Text(
                I18n.s(
                    "出库统计包含已撤销的出库和撤销产生的出库，不等于净消耗。",
                    "Includes reversed outbound entries and removals created by Undo. Not net usage."
                ),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenAll() }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                I18n.s(
                    "${s.month.label()}全部流水",
                    "All records in ${s.month.label()}"
                ),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            Text("›", fontSize = 15.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun StatCell(value: String, label: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = color)
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun monthItemTitle(row: MonthItemRow): String {
    val spec = row.itemSpec.trim()
    return if (spec.isEmpty()) row.itemName else I18n.s("${row.itemName}（$spec）", "${row.itemName} ($spec)")
}

@Composable
private fun MonthRow(r: MonthItemRow, tab: StatsTab, onClick: () -> Unit) {
    val showAdjustments = tab == StatsTab.INVENTORY && r.adjustCount > 0
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (showAdjustments) Modifier.heightIn(min = 90.dp) else Modifier.height(70.dp))
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable { onClick() }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                monthItemTitle(r),
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (tab == StatsTab.INVENTORY) {
                Text(
                    I18n.s(
                        "入库 ${fmtQty(r.inQty)} · 出库 ${fmtQty(r.outQty)}",
                        "In ${fmtQty(r.inQty)} · Out ${fmtQty(r.outQty)}"
                    ),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (showAdjustments) {
                    val net = (if (r.adjustQty > 0) "+" else "") + fmtQty(r.adjustQty)
                    val records = r.adjustCount
                    val adjustmentUnit = UnitNames.of(r.unit)
                    Text(I18n.s("净调整 $net $adjustmentUnit · $records 笔",
                        "Net adjustments $net $adjustmentUnit · ${records} ${if (records == 1) "record" else "records"}"),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Text(
                    I18n.s("出库笔数：${r.recordCount}", "Outbound records: ${r.recordCount}"),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                if (tab == StatsTab.INVENTORY) I18n.s("结存 ${fmtQty(r.endQty)}", "Balance ${fmtQty(r.endQty)}")
                else I18n.s("出库 ${fmtQty(r.outQty)}", "Outbound ${fmtQty(r.outQty)}"),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = if (tab == StatsTab.CONSUMPTION) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.primary
            )
            Text(UnitNames.of(r.unit), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            "›",
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp)
        )
    }
}

@Composable
private fun MonthPickerDialog(
    months: List<YearMonth>,
    current: YearMonth,
    onPick: (YearMonth) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(I18n.s("选择月份", "Select month"), fontSize = 16.sp, fontWeight = FontWeight.Medium) },
        text = {
            if (months.isEmpty()) {
                Text(I18n.s("暂无历史记录", "No history yet"), fontSize = 13.sp)
            } else {
                Column(
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    months.forEach { m ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .clickable { onPick(m) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                m.label(),
                                fontSize = 15.sp,
                                color = if (m == current) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            if (m == current) {
                                Text(
                                    "✓",
                                    fontSize = 15.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {}
    )
}

/** 明细页：某商品在某月的全部流水，或某月全部流水 */
@Composable
private fun DetailScreen(
    detail: StatsDetailPhase.Open,
    onBack: () -> Unit,
    onRetry: (StatsDetailPhase.Unavailable) -> Unit
) {
    val request = detail.request
    val wholeMonth = request.target is StatsDetailTarget.WholeMonth
    var filter by remember(request) { mutableStateOf(StatsDetailFilter()) }
    val readyRows = (detail as? StatsDetailPhase.Ready)?.rows
    // Draft typing does not scan the records; apply explicitly once. Key by
    // the exact ready state and applied filter, never by another month/item.
    val selectedRows = remember(detail, filter.type, filter.appliedName) {
        if (readyRows == null) emptyList() else selectStatsDetailRows(readyRows, filter, wholeMonth)
    }
    val title = when (val target = request.target) {
        StatsDetailTarget.WholeMonth -> I18n.s(
            "${request.month.label()}全部流水", "All records in ${request.month.label()}"
        )
        is StatsDetailTarget.Item -> {
            val spec = target.spec.trim()
            if (spec.isEmpty()) target.name else I18n.s("${target.name}（$spec）", "${target.name} ($spec)")
        }
    }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().testTag("stats.detail.screen")) {
        TextButton(
            onClick = onBack,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("stats.detail.back")
        ) {
            Text(I18n.s("返回", "Back"), modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center)
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("stats.detail.list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "title") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().testTag("stats.detail.title"))
                    Text(request.month.label(), fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().testTag("stats.detail.month"))
                }
            }
            when (detail) {
                is StatsDetailPhase.Loading -> item(key = "loading") {
                    Text(I18n.s("正在读取所选流水…", "Reading selected records…"),
                        modifier = Modifier.fillMaxWidth().testTag("stats.detail.loading"))
                }
                is StatsDetailPhase.Unavailable -> {
                    item(key = "unavailable") {
                        Text(I18n.s("无法读取所选流水。可手动重试。",
                            "Could not read the selected records. You can retry manually."),
                            modifier = Modifier.fillMaxWidth().testTag("stats.detail.unavailable"))
                    }
                    item(key = "retry") {
                        TextButton(
                            onClick = { onRetry(detail) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("stats.detail.retry")
                        ) {
                            Text(I18n.s("重试", "Retry"), modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center)
                        }
                    }
                }
                is StatsDetailPhase.Ready -> {
                    item(key = "filters") {
                        StatsDetailFilterControls(
                            filter = filter, wholeMonth = wholeMonth,
                            total = detail.rows.size, shown = selectedRows.size,
                            onChange = { transform -> filter = transform(filter) }
                        )
                    }
                    if (detail.rows.isEmpty()) {
                        item(key = "empty") {
                            val message = when (request.target) {
                                StatsDetailTarget.WholeMonth -> I18n.s("该月没有记录", "No records for this month")
                                is StatsDetailTarget.Item -> I18n.s("所选商品在该月没有记录", "No records for the selected item this month")
                            }
                            Text(message, modifier = Modifier.fillMaxWidth().testTag("stats.detail.empty"))
                        }
                    } else if (selectedRows.isEmpty()) {
                        item(key = "no_matches") {
                            Text(I18n.s("没有符合筛选条件的流水。", "No records match these filters."),
                                modifier = Modifier.fillMaxWidth().testTag("stats.detail.noMatches"))
                        }
                    } else {
                        items(selectedRows, key = { it.id }) { d -> DetailRowItem(d) }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatsDetailFilterControls(
    filter: StatsDetailFilter,
    wholeMonth: Boolean,
    total: Int,
    shown: Int,
    onChange: ((StatsDetailFilter) -> StatsDetailFilter) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag("stats.detail.filters"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            I18n.s("显示 $shown / $total 笔流水", "Showing $shown of $total records"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().testTag("stats.detail.filterCount")
        )
        if (total > 0) {
            Text(I18n.s("流水类型", "Record type"), fontWeight = FontWeight.Medium)
            val fontScale = LocalDensity.current.fontScale
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compact = maxWidth < 300.dp || fontScale > 1.3f
                val choices = StatsDetailTypeFilter.entries
                Column(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (compact) {
                        choices.forEach { choice ->
                            StatsDetailFilterOption(choice, filter.type == choice,
                                Modifier.fillMaxWidth()) { onChange { current -> current.copy(type = choice) } }
                        }
                    } else {
                        choices.chunked(2).forEach { pair ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                pair.forEach { choice ->
                                    StatsDetailFilterOption(choice, filter.type == choice,
                                        Modifier.weight(1f)) { onChange { current -> current.copy(type = choice) } }
                                }
                            }
                        }
                    }
                }
            }
            if (wholeMonth) {
                OutlinedTextField(
                    value = filter.nameDraft,
                    onValueChange = { value -> onChange { current -> current.editName(value) } },
                    modifier = Modifier.fillMaxWidth().testTag("stats.detail.filterName"),
                    label = { Text(I18n.s("商品名称", "Item name")) },
                    supportingText = { Text(I18n.s("最多128个字符，过长编辑不会应用。", "Up to 128 characters. Longer edits are not applied.")) },
                    singleLine = true
                )
                if (filter.hasPendingName) {
                    Text(I18n.s("应用名称筛选后更新结果。", "Apply the name filter to update results."),
                        modifier = Modifier.fillMaxWidth().testTag("stats.detail.filterPending"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(
                    onClick = { onChange { current -> current.applyName() } },
                    enabled = filter.hasPendingName,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("stats.detail.filterApply")
                ) { Text(I18n.s("应用名称筛选", "Apply name filter"), textAlign = TextAlign.Center, onTextLayout = {}) }
            }
            TextButton(
                onClick = { onChange { StatsDetailFilter() } },
                enabled = !filter.isDefault,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("stats.detail.filterClear")
            ) { Text(I18n.s("清除筛选", "Clear filters"), textAlign = TextAlign.Center, onTextLayout = {}) }
            Text(
                I18n.s("按记录类型筛选，保留已撤销的流水，不等于净消耗。", "Filters use the recorded type, including reverted entries. Not net usage."),
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().testTag("stats.detail.filterDisclosure")
            )
        }
    }
}

@Composable
private fun StatsDetailFilterOption(
    option: StatsDetailTypeFilter,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val label = when (option) {
        StatsDetailTypeFilter.ALL -> I18n.s("全部", "All")
        StatsDetailTypeFilter.INBOUND -> I18n.s("入库", "Inbound")
        StatsDetailTypeFilter.OUTBOUND -> I18n.s("出库", "Outbound")
        StatsDetailTypeFilter.ADJUSTMENT -> I18n.s("调整", "Adjustments")
    }
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .testTag("stats.detail.filterType." + option.name.lowercase(Locale.ROOT))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        // Use the measured annotated-text layout for accessibility/test layout evidence.
        // The empty callback selects that path without retaining text layout or changing state.
        Text(label, textAlign = TextAlign.Center,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            onTextLayout = {})
    }
}

@Composable
private fun DetailRowItem(d: DetailRow) {
    val isPhysicalCount = d.type == RecType.ADJUST && d.reason == PhysicalCountAudit.REASON
    val typeText = when (d.type) {
        "IN" -> I18n.s("入库", "Add Stock")
        "OUT" -> I18n.s("出库", "Remove")
        "ADJUST" -> if (isPhysicalCount) I18n.s("实盘调整", "Count correction") else I18n.s("调整", "Adjust")
        else -> d.type
    }
    val tint = when (d.type) {
        "IN" -> MaterialTheme.colorScheme.primary
        "OUT" -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val reverted = d.revertedBy != null

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    d.itemName,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (reverted) {
                    Text(
                        I18n.s("  已撤销", "  Reverted"),
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                fmtDateTime(d.createdAt) + (RecordNotes.of(d.note)?.let { " · $it" } ?: ""),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (isPhysicalCount) {
                Text(
                    "${fmtQty(d.beforeQty)} → ${fmtQty(d.afterQty)} ${UnitNames.of(d.unit)}",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(typeText, fontSize = 11.sp, color = tint)
            Text(
                (if (d.delta > 0) "+" else "") + fmtQty(d.delta) + " " + UnitNames.of(d.unit),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = if (reverted) MaterialTheme.colorScheme.onSurfaceVariant else tint
            )
        }
    }
}

private fun fmtDateTime(ms: Long): String {
    // 日期格式也要跟随语言：中文用「11月9日」，英文用「Nov 9」
    val pattern = if (I18n.lang == Lang.ZH) "M月d日 HH:mm" else "MMM d, HH:mm"
    val locale = if (I18n.lang == Lang.ZH) Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH
    return SimpleDateFormat(pattern, locale).format(Date(ms))
}
