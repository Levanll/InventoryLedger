package cn.levanll.inventory.ui

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import cn.levanll.inventory.MainActivity
import cn.levanll.inventory.domain.recovery.RecoveryDocumentWriteResult
import cn.levanll.inventory.domain.recovery.SelectedRecoveryDocument
import cn.levanll.inventory.i18n.I18n
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

/** One explicit picker and one explicit Save now per exact visit. Never restore or mutate inventory. */
@Composable
internal fun RecoverySaveScreen(
    vm: MainViewModel, activity: MainActivity?, onClose: () -> Unit, isCurrent: () -> Boolean
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val owner = remember(vm, activity, lifecycle) {
        RecoverySaveAdmission<SelectedRecoveryDocument>(processRecoverySaveDrain)
    }
    var shown by remember(owner) { mutableStateOf(owner.phase) }
    val rendered = shown
    var launcher by remember(owner) { mutableStateOf<ActivityResultLauncher<Intent>?>(null) }
    var work by remember(owner) { mutableStateOf<Job?>(null) }
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState == Lifecycle.State.RESUMED) }

    fun publish() { shown = owner.phase }
    fun priority(
        settings: SettingsUiState = vm.settings.value,
        download: DownloadUiState = vm.download.value,
        inventory: InventoryUiState = vm.inventory.value,
        count: CountDialogState = vm.physicalCountDialog.value,
        update: OriginalUpdateUiState = vm.originalUpdater.state.value
    ): Boolean = recoveryReviewAllowed(settings, download, inventory.allowsRestockAfterExpiry,
        count === CountDialogState.Closed) && recoverySaveUpdaterReady(update)

    fun visitCurrent(): Boolean = scope.isActive && isCurrent() &&
        activity != null && !activity.isFinishing && !activity.isDestroyed && priority()
    fun gate(): Boolean = visitCurrent() && lifecycle.currentState == Lifecycle.State.RESUMED

    fun invalidate() {
        owner.preempt()
        publish()
        work?.cancel()
    }

    fun unregister() {
        val previous = launcher
        launcher = null
        previous?.unregister()
    }

    DisposableEffect(owner, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            resumed = lifecycle.currentState == Lifecycle.State.RESUMED
            // Pausing for our external picker is expected. A picker result is
            // only staged in this visit, never a grant to write in background.
            if ((event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) &&
                owner.phase !is RecoverySaveAdmission.Phase.Picking) invalidate()
            if (event == Lifecycle.Event.ON_DESTROY) {
                owner.retire()
                work?.cancel()
                unregister()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            owner.retire()
            work?.cancel()
            unregister()
        }
    }
    LaunchedEffect(vm, owner) {
        vm.settings.collect { if (!priority(settings = it) || !visitCurrent()) invalidate() }
    }
    LaunchedEffect(vm, owner) {
        vm.download.collect { if (!priority(download = it) || !visitCurrent()) invalidate() }
    }
    LaunchedEffect(vm, owner) {
        vm.inventory.collect { if (!priority(inventory = it) || !visitCurrent()) invalidate() }
    }
    LaunchedEffect(vm, owner) {
        vm.physicalCountDialog.collect { if (!priority(count = it) || !visitCurrent()) invalidate() }
    }
    LaunchedEffect(vm, owner) {
        vm.originalUpdater.state.collect { if (!priority(update = it) || !visitCurrent()) invalidate() }
    }

    // Fresh displayed readiness, not an authority by itself.
    val settings by vm.settings.collectAsState()
    val download by vm.download.collectAsState()
    val inventory by vm.inventory.collectAsState()
    val count by vm.physicalCountDialog.collectAsState()
    val update by vm.originalUpdater.state.collectAsState()
    val ready = resumed && priority(settings, download, inventory, count, update) && gate()

    fun choose(expected: RecoverySaveAdmission.Phase<SelectedRecoveryDocument>) {
        val host = activity ?: return
        val picking = owner.begin(expected, ::gate) ?: return
        publish()
        try {
            // New process-local random key per picker, never rememberSaveable.
            // A recreated screen cannot adopt the previous callback.
            val registration = host.activityResultRegistry.register(
                "inventory.recovery.save." + UUID.randomUUID().toString(),
                ActivityResultContracts.StartActivityForResult()
            ) { result ->
                if (owner.phase !== picking) return@register
                if (!visitCurrent()) {
                    invalidate()
                } else if (result.resultCode != Activity.RESULT_OK) {
                    if (!owner.returned(picking, null, ::visitCurrent) && owner.phase === picking) invalidate()
                } else {
                    val selected = try {
                        val data = result.data
                        val uri = data?.data
                        if (uri != null && data != null)
                            SelectedRecoveryDocument.fromCreateDocument(host, uri, data.flags)
                        else null
                    } catch (_: Exception) { null }
                    if (selected == null) owner.pickerUnavailable(picking)
                    else if (!owner.returned(picking, selected, ::visitCurrent) && owner.phase === picking) invalidate()
                }
                publish()
            }
            launcher = registration
            if (!owner.canLaunch(picking, ::gate)) {
                invalidate()
                unregister()
                return
            }
            registration.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "InventoryLedger-recovery.json")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            })
        } catch (_: Exception) {
            owner.pickerUnavailable(picking)
            publish()
            unregister()
        }
    }

    fun save(expected: RecoverySaveAdmission.Phase<SelectedRecoveryDocument>) {
        // The returned URI is not sufficient. Require a separate explicit tap
        // with the same current route, selected phase and fresh RESUMED gate.
        val permit = owner.reserve(expected, ::gate) { it.hasCurrentGrant() }
        publish()
        if (permit == null) return
        if (!owner.canWrite(permit, ::gate) || !permit.value.hasCurrentGrant()) {
            owner.drained(permit) // No Job or physical work was started.
            invalidate()
            return
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!owner.canWrite(permit, ::gate) || !permit.value.hasCurrentGrant()) {
                    invalidate()
                    return@launch
                }
                val result = vm.saveRecoveryDocument(permit.value)
                currentCoroutineContext().ensureActive()
                val terminal = when (result) {
                    RecoveryDocumentWriteResult.CaptureUnavailable ->
                        RecoverySaveAdmission.Phase.Terminal(RecoverySaveAdmission.Result.UNAVAILABLE)
                    RecoveryDocumentWriteResult.DestinationUnverified ->
                        RecoverySaveAdmission.Phase.Terminal(RecoverySaveAdmission.Result.UNVERIFIED)
                    is RecoveryDocumentWriteResult.Verified ->
                        RecoverySaveAdmission.Phase.Terminal(RecoverySaveAdmission.Result.VERIFIED,
                            result.byteCount, result.preflight.blockers.isNotEmpty())
                }
                if (owner.canWrite(permit, ::gate)) owner.finish(permit, terminal, ::gate)
                else invalidate()
                publish()
            } catch (e: CancellationException) {
                // A cancelled or detached write is never reported as success.
                if (currentCoroutineContext().isActive) invalidate()
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                owner.finish(permit, RecoverySaveAdmission.Phase.Terminal(
                    RecoverySaveAdmission.Result.UNVERIFIED), ::gate)
                publish()
            }
        }
        // Completion, not a UI cancellation, releases exact physical ownership.
        // Register before start; cancellation before body is also terminal.
        job.invokeOnCompletion { owner.drained(permit) }
        work = job
        if (owner.canWrite(permit, ::gate) && permit.value.hasCurrentGrant()) job.start()
        else { job.cancel(); invalidate() }
    }

    fun close() {
        owner.retire()
        work?.cancel()
        unregister()
        onClose()
    }
    BackHandler { close() }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .statusBarsPadding().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
        .testTag("recovery.save.screen"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("recovery.save.list"),
            verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 8.dp)) {
            item { Text(I18n.s("保存恢复文档", "Save recovery document"), style = MaterialTheme.typography.titleLarge) }
            item { Text(I18n.s("保存当前六表库存逻辑记录，包括已移除、零库存、历史、备注、条码、分类及学习记录。",
                "Save current logical inventory records from all six tables, including removed and zero-stock items, history, notes, barcodes, categories and learned records.")) }
            item { Text(I18n.s("文件未加密，可能含私密内容及设备图片位置引用。请选择你信任的位置；云文档提供程序可能将文件上传。",
                "The file is unencrypted and may contain sensitive content and device image location references. Choose a location you trust; a cloud document provider may upload the file.")) }
            item { Text(I18n.s("不含实际图片、独立应用设置或凭据库。最多 8 MiB、100,000 条记录；超限不截断。",
                "No actual images, separate app settings or credential stores. Limit: 8 MiB and 100,000 rows; oversized data is not truncated.")) }
            item { Text(I18n.s("选完文件后还需明确点击保存；此时才读取数据库。取消或失败可能留下空白或不完整文件。",
                "After choosing a file, explicitly tap Save now; the database is captured then. Cancel or failure may leave an empty or partial file.")) }
            item { Text(I18n.s("本次只保存并立即读回核验，不证明文件将来可用、真实或可恢复。目前不支持恢复；请保留原应用和原数据。",
                "This only saves and verifies immediate readback, not future availability, authenticity or restore safety. Restore is not available; keep the original app and data.")) }
            item {
                if (!ready && rendered is RecoverySaveAdmission.Phase.Consent) {
                    Text(if (!recoverySaveUpdaterReady(update))
                        I18n.s("本机原版更新或安装状态尚未确认，或更新操作尚未结束；暂不可保存。此就绪检查不代表互联网可达性。",
                            "Local original update or installation state is unconfirmed, or an update operation is active. Saving is unavailable. This readiness check is not an Internet reachability test.")
                    else I18n.s("暂不可保存。请完成当前库存和更新操作。", "Saving is temporarily unavailable. Finish current stock and update operations."))
                }
                when (rendered) {
                    is RecoverySaveAdmission.Phase.Consent -> Unit
                    is RecoverySaveAdmission.Phase.Picking ->
                        Text(I18n.s("正在等待系统文件选择。", "Waiting for the system file picker."))
                    is RecoverySaveAdmission.Phase.Selected ->
                        Text(I18n.s("已选择位置；尚未读取库存或写入文档。", "Location selected; inventory has not been captured or written."))
                    is RecoverySaveAdmission.Phase.Writing ->
                        Text(I18n.s("正在保存并核验…", "Saving and verifying…"))
                    is RecoverySaveAdmission.Phase.Terminal -> Text(when (rendered.result) {
                        RecoverySaveAdmission.Result.CANCELLED -> I18n.s("未保存；可能留下占位文件。", "Not saved; a placeholder may remain.")
                        RecoverySaveAdmission.Result.UNAVAILABLE -> I18n.s("无法完成保存；未确认文件内容。", "Could not save; document contents are unconfirmed.")
                        RecoverySaveAdmission.Result.BUSY -> I18n.s("前一次保存尚未完全结束，请稍后重新进入。", "A previous save has not fully finished. Reopen this page later.")
                        RecoverySaveAdmission.Result.UNVERIFIED -> I18n.s("文件未核验，可能为空或不完整。请勿将其当作可恢复备份。",
                            "The document is unverified and may be empty or partial. Do not rely on it as a restorable backup.")
                        RecoverySaveAdmission.Result.VERIFIED -> I18n.s(
                            "即时读回核验完成：${rendered.bytes} 字节。仍不能恢复。",
                            "Immediate readback verified: ${rendered.bytes} bytes. Restore is still unavailable.") +
                            if (rendered.hasBlockers) I18n.s(" 合约发现存在恢复阻断。", " Contract findings include restore blockers.") else ""
                    }, modifier = Modifier.testTag("recovery.save.receipt"))
                }
            }
        }
        if (rendered is RecoverySaveAdmission.Phase.Consent) {
            TextButton(onClick = { choose(rendered) }, enabled = ready,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("recovery.save.choose")) {
                Text(I18n.s("选择保存位置", "Choose save location"))
            }
        } else if (rendered is RecoverySaveAdmission.Phase.Selected) {
            TextButton(onClick = { save(rendered) }, enabled = ready,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("recovery.save.write")) {
                Text(I18n.s("立即保存", "Save now"))
            }
        }
        TextButton(onClick = ::close, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .testTag("recovery.save.close")) { Text(I18n.s("关闭", "Close")) }
    }
}
