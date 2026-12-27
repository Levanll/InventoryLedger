package cn.levanll.inventory.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import cn.levanll.inventory.domain.recovery.RecoveryLocalObservation
import cn.levanll.inventory.domain.recovery.RecoveryPreflightFinding
import cn.levanll.inventory.i18n.I18n
import kotlinx.coroutines.flow.collect

/** A nested Settings page, not an additional modal competing with the global update dialogs. */
@Composable
internal fun RecoveryLocalReviewScreen(vm: MainViewModel, onClose: () -> Unit, isCurrent: () -> Boolean = { true }) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    val registry = LocalActivityResultRegistryOwner.current?.activityResultRegistry
    val scope = rememberCoroutineScope()
    val settings by vm.settings.collectAsState()
    val inventory by vm.inventory.collectAsState()
    val count by vm.physicalCountDialog.collectAsState()
    val download by vm.download.collectAsState()
    val ioBusy by vm.recoveryIoBusy.collectAsState()
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    fun routeWith(
        settings: SettingsUiState = vm.settings.value,
        download: DownloadUiState = vm.download.value,
        inventory: InventoryUiState = vm.inventory.value,
        count: CountDialogState = vm.physicalCountDialog.value
    ): Boolean = isCurrent() &&
        recoveryReviewAllowed(settings, download, inventory.allowsRestockAfterExpiry, count === CountDialogState.Closed)
    fun foreground() = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    val export = remember(vm, scope, lifecycle, registry, context) {
        RecoveryExportUiController(scope, RegistryRecoveryPicker(registry, lifecycle),
            { uri -> prepareSelectedRecoveryDocument(context, uri) }, vm::exportRecoveryDocument,
            { routeWith() }, ::foreground, { !vm.recoveryIoBusy.value })
    }
    fun gateNow(): Boolean = routeWith() && foreground() && export.state.value is RecoveryExportUiState.Closed
    val controller = remember(vm, scope, lifecycle, export) {
        RecoveryReviewUiController(scope, vm::readLocalRecoveryReview, ::gateNow)
    }
    // Capture exact instances rendered by this composition, not a newly
    // published state through a delegated getter in a delayed callback.
    val displayedState = controller.state.collectAsState().value
    val exportState = export.state.collectAsState().value
    val allowed = resumed && recoveryReviewAllowed(settings, download,
        inventory.allowsRestockAfterExpiry, count === CountDialogState.Closed) && gateNow()

    fun observeRoute(observedAllowed: Boolean) {
        if (!observedAllowed || !gateNow()) controller.preempt()
        export.reconcile(observedAllowed)
    }
    DisposableEffect(controller, export, lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = foreground()
            observeRoute(routeWith())
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            export.dispose()
            controller.dispose()
        }
    }
    // Refuse observed blocked state and fresh blocked gates. StateFlow can
    // conflate transient values; no claim of detecting every unseen event.
    LaunchedEffect(vm, controller, export) {
        vm.settings.collect { observed -> observeRoute(routeWith(settings = observed)) }
    }
    LaunchedEffect(vm, controller, export) {
        vm.download.collect { observed -> observeRoute(routeWith(download = observed)) }
    }
    LaunchedEffect(vm, controller, export) {
        vm.inventory.collect { observed -> observeRoute(routeWith(inventory = observed)) }
    }
    LaunchedEffect(vm, controller, export) {
        vm.physicalCountDialog.collect { observed -> observeRoute(routeWith(count = observed)) }
    }
    LaunchedEffect(vm, export) {
        vm.recoveryIoBusy.collect { observed -> export.reconcile(observedIoAvailable = !observed) }
    }
    fun close() {
        try { onClose() } finally {
            export.dispose()
            controller.dispose()
        }
    }
    if (exportState !is RecoveryExportUiState.Closed) {
        BackHandler { export.close(exportState) }
        RecoveryExportDisclosure(exportState,
            allowed = resumed && routeWith(settings, download, inventory, count) && routeWith() &&
                foreground() && !ioBusy && !vm.recoveryIoBusy.value,
            onChoose = { export.choose(exportState) },
            onConfirm = { export.confirm(exportState) },
            onClose = { export.close(exportState) },
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .statusBarsPadding().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
                .testTag("recovery.export.screen"))
        return
    }
    BackHandler { close() }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .statusBarsPadding().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("recovery.review.screen"),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("recovery.review.list"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "title") {
                Text(I18n.s("本地恢复合约检查", "Local recovery contract review"),
                    modifier = Modifier.fillMaxWidth().testTag("recovery.review.title"),
                    style = MaterialTheme.typography.titleLarge)
            }
            item(key = "scope") {
                RecoveryReviewText(I18n.s("手动按现有恢复合约检查 Next 当前库存数据库。",
                    "Manually review the current Next inventory database against the existing recovery contract."), "scope")
            }
            item(key = "memory") {
                RecoveryReviewText(I18n.s("检查在本机内存读取合约所需的完整记录，包括私密字段。",
                    "The check reads complete records required by the contract in local memory, including private fields."), "memory")
            }
            item(key = "privacy") {
                RecoveryReviewText(I18n.s("本地检查仅显示发现类别及数量，不显示原始记录，不导出、不上传。",
                    "This local check shows only finding categories and counts. It does not show raw records, export or upload."), "privacy")
            }
            item(key = "limits") {
                RecoveryReviewText(I18n.s("检查有数据量上限；异常或超限时不会显示部分结果。",
                    "The check has data limits. Invalid or excessive data produces no partial result."), "limits")
            }
            item(key = "safety") {
                RecoveryReviewText(I18n.s("本地检查不是备份、导出、恢复或恢复安全证明。不会修改库存。",
                    "The local check is not a backup, export, restore or proof of restore safety. It does not change stock."), "safety")
            }
            item(key = "export") {
                TextButton(onClick = {
                    export.open(exportState) {
                        controller.state.value === displayedState && displayedState !is RecoveryReviewUiState.Loading
                    }
                    if (export.state.value !is RecoveryExportUiState.Closed) controller.preempt()
                }, enabled = allowed && !ioBusy && displayedState !is RecoveryReviewUiState.Loading,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("recovery.review.export")) {
                    Text(I18n.s("保存恢复文档", "Save recovery document"), modifier = Modifier.fillMaxWidth())
                }
            }
            // If a higher-priority condition has just arrived, immediately
            // hide rows even before the flow observer finishes invalidation.
            if (!allowed) {
                item(key = "blocked") {
                    RecoveryReviewText(I18n.s("暂不可检查。请等待初始化完成或结束当前库存、更新操作。",
                        "Review temporarily unavailable. Wait for initialization or finish the current stock or update decision."), "blocked")
                }
            } else when (val current = displayedState) {
                is RecoveryReviewUiState.Idle -> item(key = "idle") {
                    RecoveryReviewText(I18n.s("尚未检查。点击下方按钮开始。",
                        "Not checked yet. Use the button below to begin."), "idle")
                }
                is RecoveryReviewUiState.Loading -> item(key = "loading") {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        CircularProgressIndicator()
                        RecoveryReviewText(I18n.s("正在检查…", "Checking…"), "loading")
                    }
                }
                is RecoveryReviewUiState.Terminal -> when (val result = current.observation) {
                    RecoveryLocalObservation.Unavailable -> item(key = "unavailable") {
                        RecoveryReviewText(I18n.s("无法完成本次检查。没有部分结果，可手动重试。",
                            "This check could not complete. No partial result. You can retry manually."), "unavailable")
                    }
                    is RecoveryLocalObservation.Ready -> {
                        item(key = "ready") {
                            RecoveryReviewText(I18n.s("本次有界检查已完成，不会自动更新。",
                                "This bounded check completed. Results are not updated live."), "ready")
                        }
                        if (result.report.blockers.isEmpty() && result.report.warnings.isEmpty()) {
                            item(key = "empty") {
                                RecoveryReviewText(I18n.s("本次检查未发现合约异常；不代表可以安全恢复。",
                                    "No contract findings in this check. This does not establish restore safety."), "empty")
                            }
                        }
                        item(key = "overlap") {
                            RecoveryReviewText(I18n.s("阻断和警告可能涉及同一记录，数量不是互不重复的记录数。",
                                "Blockers and warnings may concern the same record. Counts are not distinct record totals."), "overlap")
                        }
                        item(key = "blocker-heading") {
                            RecoveryReviewText(I18n.s("合约阻断", "Contract blockers"), "blocker.heading", title = true)
                        }
                        if (result.report.blockers.isEmpty()) {
                            item(key = "blocker-empty") {
                                RecoveryReviewText(I18n.s("本次无阻断发现。", "No blockers in this check."), "blocker.empty")
                            }
                        } else result.report.blockers.forEach { (finding, count) ->
                            item(key = "blocker-${finding.code}-label") {
                                RecoveryReviewText(recoveryFindingLabel(finding), "blocker.${finding.code}.label")
                            }
                            item(key = "blocker-${finding.code}-count") {
                                RecoveryReviewText(I18n.s("数量：$count", "Count: $count"), "blocker.${finding.code}.count")
                            }
                        }
                        item(key = "warning-heading") {
                            RecoveryReviewText(I18n.s("合约警告", "Contract warnings"), "warning.heading", title = true)
                        }
                        if (result.report.warnings.isEmpty()) {
                            item(key = "warning-empty") {
                                RecoveryReviewText(I18n.s("本次无警告发现。", "No warnings in this check."), "warning.empty")
                            }
                        } else result.report.warnings.forEach { (finding, count) ->
                            item(key = "warning-${finding.code}-label") {
                                RecoveryReviewText(recoveryFindingLabel(finding), "warning.${finding.code}.label")
                            }
                            item(key = "warning-${finding.code}-count") {
                                RecoveryReviewText(I18n.s("数量：$count", "Count: $count"), "warning.${finding.code}.count")
                            }
                        }
                    }
                }
            }
        }
        TextButton(
            onClick = { if (!vm.recoveryIoBusy.value) controller.check(displayedState) },
            enabled = allowed && !ioBusy && displayedState !is RecoveryReviewUiState.Loading,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("recovery.review.check"),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(if (displayedState is RecoveryReviewUiState.Terminal && allowed) I18n.s("重新检查", "Check again")
                else I18n.s("开始检查", "Check now"), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        }
        TextButton(
            onClick = { close() },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("recovery.review.close"),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(I18n.s("关闭", "Close"), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun RecoveryReviewText(text: String, tag: String, title: Boolean = false) {
    Text(text, modifier = Modifier.fillMaxWidth().testTag("recovery.review.$tag"),
        style = if (title) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
}

/** Exhaustive, fixed bilingual labels; no raw document value is used here. */
internal fun recoveryFindingLabel(finding: RecoveryPreflightFinding): String = when (finding) {
    RecoveryPreflightFinding.CATEGORY_DEPTH_MISMATCH -> I18n.s("分类层级不一致", "Category depth mismatch")
    RecoveryPreflightFinding.STALE_ITEM_CATEGORY -> I18n.s("商品引用缺失分类", "Items reference missing categories")
    RecoveryPreflightFinding.STALE_CATEGORY_RULE_CATEGORY -> I18n.s("分类规则引用缺失分类", "Category rules reference missing categories")
    RecoveryPreflightFinding.STALE_BARCODE_MEMO_CATEGORY -> I18n.s("条码备忘引用缺失分类", "Barcode memos reference missing categories")
    RecoveryPreflightFinding.STALE_LAST_CATEGORY -> I18n.s("上次分类引用缺失或异常", "Last category reference missing or invalid")
    RecoveryPreflightFinding.NEGATIVE_RECORD_BALANCE -> I18n.s("出入库记录余额为负", "Negative recorded stock balances")
    RecoveryPreflightFinding.OPAQUE_IMAGE_URI -> I18n.s("含图片位置引用（未读取图片）", "Image location references (images not read)")
    RecoveryPreflightFinding.NEGATIVE_ITEM_QUANTITY -> I18n.s("账面库存为负", "Negative item stock quantities")
    RecoveryPreflightFinding.INCOMPLETE_EXPIRY -> I18n.s("启用保质期但信息不完整", "Incomplete enabled expiry data")
    RecoveryPreflightFinding.FUTURE_CATEGORY_BINDING_ITEM -> I18n.s("商品缺失分类编号超出已分配上限", "Missing category IDs above recorded limit (items)")
    RecoveryPreflightFinding.FUTURE_CATEGORY_BINDING_CATEGORY_RULE -> I18n.s("规则缺失分类编号超出已分配上限", "Missing category IDs above recorded limit (rules)")
    RecoveryPreflightFinding.FUTURE_CATEGORY_BINDING_BARCODE_MEMO -> I18n.s("条码备忘缺失分类编号超出已分配上限", "Missing category IDs above recorded limit (barcode memos)")
    RecoveryPreflightFinding.FUTURE_CATEGORY_BINDING_LAST_MEMO -> I18n.s("上次分类缺失编号超出已分配上限", "Missing last category ID above recorded limit")
    RecoveryPreflightFinding.UNSUPPORTED_LAST_CATEGORY_MEMO -> I18n.s("上次分类备忘不符合合约", "Last category memo outside contract")
    RecoveryPreflightFinding.EXHAUSTED_SEQUENCE_CATEGORY -> I18n.s("分类编号序列达到上限", "Category ID sequence exhausted")
    RecoveryPreflightFinding.EXHAUSTED_SEQUENCE_ITEM -> I18n.s("商品编号序列达到上限", "Item ID sequence exhausted")
    RecoveryPreflightFinding.EXHAUSTED_SEQUENCE_STOCK_RECORD -> I18n.s("出入库记录编号序列达到上限", "Stock record ID sequence exhausted")
    RecoveryPreflightFinding.EXHAUSTED_SEQUENCE_CATEGORY_RULE -> I18n.s("分类规则编号序列达到上限", "Category rule ID sequence exhausted")
    RecoveryPreflightFinding.EXHAUSTED_SEQUENCE_BARCODE_MEMO -> I18n.s("条码备忘编号序列达到上限", "Barcode memo ID sequence exhausted")
    RecoveryPreflightFinding.UNSUPPORTED_SEED_VERSION -> I18n.s("初始化版本不符合合约", "Seed version outside contract")
    RecoveryPreflightFinding.UNSUPPORTED_DEFAULT_THRESHOLD -> I18n.s("默认库存阈值不符合合约", "Default stock threshold outside contract")
}
