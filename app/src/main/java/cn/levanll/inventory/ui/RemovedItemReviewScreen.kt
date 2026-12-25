package cn.levanll.inventory.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import cn.levanll.inventory.domain.RemovedItemObservation
import cn.levanll.inventory.domain.RemovedItemRow
import cn.levanll.inventory.i18n.I18n
import kotlinx.coroutines.flow.collect
import java.util.TimeZone

/** Referential Ready identity, even when a new manual read produces equal rows. */
internal class RemovedReadyZoneKey(private val ready: RemovedItemObservation.Ready?) {
    override fun equals(other: Any?): Boolean = other is RemovedReadyZoneKey && other.ready === ready
    override fun hashCode(): Int = System.identityHashCode(ready)
}

@Composable
internal fun RemovedItemReviewScreen(
    vm: MainViewModel,
    route: RemovedSettingsPage.Removed,
    isCurrent: () -> Boolean,
    onClose: () -> Unit
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val parentCurrent by rememberUpdatedState(isCurrent)
    val scope = rememberCoroutineScope()
    val settings by vm.settings.collectAsState()
    val inventory by vm.inventory.collectAsState()
    val count by vm.physicalCountDialog.collectAsState()
    val download by vm.download.collectAsState()
    val stats by vm.statsState.collectAsState()
    fun gateWith(
        settings: SettingsUiState = vm.settings.value,
        download: DownloadUiState = vm.download.value,
        inventory: InventoryUiState = vm.inventory.value,
        count: CountDialogState = vm.physicalCountDialog.value,
        stats: StatsUiState = vm.statsState.value
    ): Boolean = parentCurrent() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        stats.detail is StatsDetailPhase.Closed &&
        recoveryReviewAllowed(settings, download, inventory.allowsRestockAfterExpiry, count === CountDialogState.Closed)

    val controller = remember(vm, route, scope, lifecycle) {
        RemovedReviewController(scope, route, { candidate -> candidate === route && gateWith() }, vm::readRemovedItems)
    }
    var epoch by remember(controller) { mutableStateOf<Any?>(null) }
    DisposableEffect(controller, lifecycle) {
        controller.attach()
        fun lifecycleChanged() {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                epoch = controller.resume()
                controller.preemptIfIneligible()
            } else {
                epoch = null
                controller.pause()
            }
        }
        val observer = LifecycleEventObserver { _, _ -> lifecycleChanged() }
        lifecycle.addObserver(observer)
        lifecycleChanged()
        onDispose {
            epoch = null
            lifecycle.removeObserver(observer)
            controller.dispose()
        }
    }

    // Both observed and fresh priority are checked. Conflation does not prove
    // every transient event was observed; actual admissions still read fresh.
    LaunchedEffect(vm, controller) {
        vm.settings.collect { observed -> if (!gateWith(settings = observed) || !gateWith()) controller.preempt() }
    }
    LaunchedEffect(vm, controller) {
        vm.download.collect { observed -> if (!gateWith(download = observed) || !gateWith()) controller.preempt() }
    }
    LaunchedEffect(vm, controller) {
        vm.inventory.collect { observed -> if (!gateWith(inventory = observed) || !gateWith()) controller.preempt() }
    }
    LaunchedEffect(vm, controller) {
        vm.physicalCountDialog.collect { observed -> if (!gateWith(count = observed) || !gateWith()) controller.preempt() }
    }
    LaunchedEffect(vm, controller) {
        vm.statsState.collect { observed -> if (!gateWith(stats = observed) || !gateWith()) controller.preempt() }
    }

    // Capture exact non-delegated phase and epoch; never adopt a later phase.
    val displayed = controller.state.collectAsState().value
    val displayedEpoch = epoch
    val entry = displayedEpoch?.let { RemovedReviewEntry(displayed, it) }
    val allowed = entry != null && gateWith(settings, download, inventory, count, stats) &&
        controller.isRenderable(entry)
    val ready = when (displayed) {
        is RemovedReviewState.ListPage -> displayed.observation as? RemovedItemObservation.Ready
        is RemovedReviewState.Details -> displayed.listObservation
        else -> null
    }
    val zone = remember(RemovedReadyZoneKey(ready)) {
        TimeZone.getDefault().clone() as TimeZone
    }
    // Only the one allowed selected Details row gets a fragment projection.
    // LazyColumn's item-provider DSL is not a composable scope.
    val selectedDetail = if (allowed && displayed is RemovedReviewState.Details) {
        remember(displayed) { removedDetailPresentation(displayed.row) }
    } else null
    fun close() {
        // The parent invalidates its exact old route first. Dispose only this
        // controller afterwards, even if the publication reentered navigation.
        try { onClose() } finally { controller.dispose() }
    }
    BackHandler {
        if (!parentCurrent() || controller.state.value !== displayed ||
            controller.currentEpoch() !== displayedEpoch) return@BackHandler
        if (displayed is RemovedReviewState.Details && entry != null &&
            controller.isRenderable(entry)) {
            controller.back(entry)
        } else {
            close()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .statusBarsPadding().navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp).testTag("removed.review.screen"),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("removed.review.list"),
            contentPadding = PaddingValues(bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "title") {
                Text(I18n.s("已从库存移除（只读）", "Removed items (read-only)"),
                    modifier = Modifier.fillMaxWidth().testTag("removed.review.title"),
                    style = MaterialTheme.typography.titleLarge)
            }
            item(key = "scope") {
                RemovedReviewText(I18n.s(
                    "查看全部分类中最近保留的已移除商品（最多 50 项）。显示当前保存的信息，而非移除时的历史快照。",
                    "View up to 50 recently retained removed items across all categories. Shows currently stored information, not a historical snapshot at removal."
                ), "removed.review.scope")
            }
            item(key = "boundary") {
                RemovedReviewText(I18n.s(
                    "不是完整删除日志、备份或恢复。不会修改库存，无法恢复、编辑或删除商品。",
                    "Not a complete removal log, backup or restore. Does not change stock; no restore, edit or delete actions."
                ), "removed.review.boundary")
            }
            if (!allowed) {
                item(key = "blocked") {
                    RemovedReviewText(I18n.s("暂不可查看。请等待初始化或结束当前库存、更新操作。",
                        "Review temporarily unavailable. Wait for initialization or finish the current stock or update decision."),
                        "removed.review.blocked")
                }
            } else when (displayed) {
                is RemovedReviewState.Idle -> item(key = "idle") {
                    RemovedReviewText(I18n.s("尚未查看。点击下方按钮开始。", "Not checked yet. Use Check below."),
                        "removed.review.idle")
                }
                is RemovedReviewState.Loading -> item(key = "loading") {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        CircularProgressIndicator()
                        RemovedReviewText(I18n.s("正在查看…", "Checking…"), "removed.review.loading")
                    }
                }
                is RemovedReviewState.ListPage -> when (val observation = displayed.observation) {
                    RemovedItemObservation.Unsupported -> item(key = "unsupported") {
                        RemovedReviewText(I18n.s("保留记录含不支持或超限的数据，未显示部分结果。",
                            "Retained rows contain unsupported or over-limit data. No partial result shown."),
                            "removed.review.unsupported")
                    }
                    RemovedItemObservation.ReadFailed -> item(key = "failed") {
                        RemovedReviewText(I18n.s("无法读取保留记录。可手动重试。",
                            "Could not read retained rows. You may retry manually."), "removed.review.failed")
                    }
                    is RemovedItemObservation.Ready -> {
                        val rows = observation.window.rows
                        item(key = "prefix") {
                            RemovedReviewText(I18n.s("本次观察到的最近保留项：${rows.size} 项。",
                                "Latest retained rows shown in this observation: ${rows.size}."), "removed.review.prefix")
                        }
                        if (observation.window.hasMoreMatchingRowsObserved) item(key = "more") {
                            RemovedReviewText(I18n.s("另观察到更早的保留记录；其余未加载。",
                                "More retained rows were observed; older rows not loaded."), "removed.review.more")
                        }
                        if (rows.isEmpty()) item(key = "empty") {
                            RemovedReviewText(I18n.s("本次未观察到保留的已移除商品。", "No retained removed rows observed."),
                                "removed.review.empty")
                        }
                        items(rows, key = { "row-${it.id}" }) { row ->
                            val canonical = entry?.let { removedReviewRowForRendered(it, row) }
                            RemovedReviewRow(row, zone, onDetail = {
                                canonical?.let { controller.viewRow(it) }
                            }, enabled = canonical != null)
                        }
                    }
                }
                is RemovedReviewState.Details -> {
                    val row = displayed.row
                    val detail = selectedDetail
                    item(key = "details-id") { RemovedReviewIdentity(row, zone) }
                    item(key = "details-explanation") {
                        RemovedReviewText(I18n.s("名称与规格是当前保存的原值。空白和特殊字符以可见转义显示，下方 U+ 序列是精确码点。",
                            "Name and spec are current stored values. Whitespace and special characters are escaped; U+ sequences are exact code points."),
                            "removed.review.details.explanation")
                    }
                    if (detail == null) item(key = "details-unavailable") {
                        RemovedReviewText(I18n.s("无法安全显示原值。", "Could not safely display the stored values."),
                            "removed.review.details.unavailable")
                    } else {
                        for (field in RemovedDetailField.values()) {
                            item(key = "field-${field.name}") {
                                val label = if (field == RemovedDetailField.NAME) I18n.s("名称", "Name") else I18n.s("规格", "Spec")
                                Text(label, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleMedium)
                                val empty = if (field == RemovedDetailField.NAME) detail.nameEmpty else detail.specEmpty
                                if (empty) RemovedReviewText(I18n.s("空字符串", "Empty string"),
                                    "removed.review.details.empty.${field.name}")
                            }
                            items(detail.chunks.filter { it.field == field }, key = { "chunk-${it.key}" }) { chunk ->
                                Column(Modifier.fillMaxWidth().testTag("removed.review.chunk.${chunk.key}"),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("${chunk.index}/${chunk.total}", Modifier.fillMaxWidth(),
                                        style = MaterialTheme.typography.labelMedium)
                                    RemovedExactText(chunk.escaped, "removed.review.escaped.${chunk.key}")
                                    RemovedExactText(chunk.codePoints, "removed.review.codepoints.${chunk.key}")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (displayed is RemovedReviewState.Details && allowed) {
            RemovedReviewButton(I18n.s("返回列表", "Back to list"), "removed.review.back",
                enabled = entry != null, onClick = { entry?.let { controller.back(it) } })
        } else {
            val label = when (displayed) {
                is RemovedReviewState.ListPage -> if (displayed.observation is RemovedItemObservation.Ready)
                    I18n.s("刷新", "Refresh") else I18n.s("重试", "Retry")
                else -> I18n.s("查看", "Check")
            }
            RemovedReviewButton(label, "removed.review.check",
                enabled = allowed && (displayed is RemovedReviewState.Idle || displayed is RemovedReviewState.ListPage),
                onClick = { entry?.let { controller.check(it) } })
        }
        // Whole captured route escape is intentionally available even blocked.
        RemovedReviewButton(I18n.s("关闭", "Close"), "removed.review.close", enabled = true, onClick = ::close)
    }
}

@Composable
private fun RemovedReviewText(value: String, tag: String) {
    Text(value, modifier = Modifier.fillMaxWidth().testTag(tag),
        style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun RemovedExactText(value: String, tag: String) {
    Text(value, modifier = Modifier.fillMaxWidth().testTag(tag),
        style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr))
}

@Composable
private fun RemovedReviewButton(label: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)) {
        Text(label, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    }
}

@Composable
private fun RemovedReviewIdentity(row: RemovedItemRow, zone: TimeZone) {
    val time = remember(row.deletedAtMillis, zone) { removedTimePresentation(row.deletedAtMillis, zone) }
    RemovedExactText(I18n.s("商品 ID：${row.id}", "Item ID: ${row.id}"), "removed.review.id.${row.id}")
    RemovedReviewText(I18n.s("记录的移除时间（毫秒）", "Recorded removed time (epoch ms)"), "removed.review.time.label.${row.id}")
    RemovedExactText(time.exactEpochMillis, "removed.review.epoch.${row.id}")
    if (time.localWithOffset != null) RemovedExactText(time.localWithOffset, "removed.review.local.${row.id}")
    else RemovedReviewText(I18n.s("未显示本地日期；以上为精确保存的毫秒值。",
        "No local date displayed; the exact stored milliseconds are above."), "removed.review.raw-time.${row.id}")
}

@Composable
private fun RemovedReviewRow(row: RemovedItemRow, zone: TimeZone, onDetail: () -> Unit, enabled: Boolean) {
    val preview = remember(row) { removedOrdinaryPreview(row) }
    Column(Modifier.fillMaxWidth().testTag("removed.review.row.${row.id}"),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        RemovedReviewIdentity(row, zone)
        if (preview != null) {
            RemovedReviewText(I18n.s("名称", "Name"), "removed.review.name.label.${row.id}")
            if (preview.name.isEmpty()) RemovedReviewText(I18n.s("空字符串", "Empty string"), "removed.review.name.empty.${row.id}")
            else RemovedExactText(preview.name, "removed.review.name.${row.id}")
            RemovedReviewText(I18n.s("规格", "Spec"), "removed.review.spec.label.${row.id}")
            if (preview.spec.isEmpty()) RemovedReviewText(I18n.s("空字符串", "Empty string"), "removed.review.spec.empty.${row.id}")
            else RemovedExactText(preview.spec, "removed.review.spec.${row.id}")
        } else {
            RemovedReviewText(I18n.s("名称或规格较长或含特殊字符，详情显示完整原值。",
                "Long or special-character name/spec; details show exact stored values."), "removed.review.special.${row.id}")
        }
        RemovedReviewButton(I18n.s("查看名称和规格（ID ${row.id}）", "View name and spec (ID ${row.id})"),
            "removed.review.detail.${row.id}", enabled = enabled, onClick = onDetail)
    }
}
