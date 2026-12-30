package cn.levanll.inventory.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import cn.levanll.inventory.domain.CountRefusal
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.UnitNames

/** Bounded domain cents are displayed without Double conversion or locale grouping. */
internal fun fmtCountCents(cents: Long, showPlus: Boolean = false): String {
    val magnitude = if (cents < 0) -cents else cents
    val prefix = if (cents < 0) "-" else if (showPlus && cents > 0) "+" else ""
    val fraction = magnitude % 100
    val suffix = when {
        fraction == 0L -> ""
        fraction % 10 == 0L -> "." + (fraction / 10)
        else -> "." + fraction.toString().padStart(2, '0')
    }
    return prefix + (magnitude / 100) + suffix
}

private fun countEntryLabel(entry: CountEntry): String =
    if (entry.spec.isBlank()) entry.name
    else I18n.s("${entry.name}（${entry.spec}）", "${entry.name} (${entry.spec})")

private fun refusalMessage(reason: CountRefusal): String = when (reason) {
    CountRefusal.INVALID_COUNT -> I18n.s("实盘数量无效。未写入调整。", "Invalid counted quantity. No adjustment was written.")
    CountRefusal.MISSING, CountRefusal.ARCHIVED ->
        I18n.s("商品已不可用。未写入调整，请回到库存列表。", "The item is unavailable. No adjustment was written. Return to the inventory list.")
    CountRefusal.MALFORMED ->
        I18n.s("现有库存或流水格式无法安全核对。未写入调整。", "Current stock or history cannot be safely verified. No adjustment was written.")
    CountRefusal.HISTORY_LIMIT ->
        I18n.s("此商品流水达到安全核对上限。未写入调整。", "This item's history reached the safe verification limit. No adjustment was written.")
    CountRefusal.STALE ->
        I18n.s("商品或库存流水已变更。未写入调整，须重新核对并重新输入实盘数量。", "The item or its stock history changed. No adjustment was written. Recheck and enter the counted quantity again.")
    CountRefusal.EXPIRY_INCREASE ->
        I18n.s("此商品有保质期记录，实盘暂不支持增加其数量。未写入调整，新批次请正常入库。", "This item tracks expiry. Counting cannot increase it for now. No adjustment was written. Use normal inbound for a new batch.")
    CountRefusal.CLOCK_BACKWARDS ->
        I18n.s("当前时间早于商品或库存流水时间。未写入调整，请核对系统时间。", "The current time is earlier than the item or stock history. No adjustment was written. Check the system clock.")
}

@Composable
internal fun PhysicalCountDialog(
    state: CountDialogState,
    onEdit: (Long, String) -> Unit,
    onConfirm: (CountDialogState.Ready) -> Unit,
    onRecheck: (CountDialogState.Refused) -> Unit,
    onRefresh: (CountDialogState) -> Unit,
    onClose: (Long) -> Unit
) {
    if (state is CountDialogState.Closed) return
    val busy = state is CountDialogState.Submitting
    val entry = when (state) {
        is CountDialogState.Loading -> state.entry
        is CountDialogState.Ready -> state.entry
        is CountDialogState.Submitting -> state.entry
        is CountDialogState.Refused -> state.entry
        is CountDialogState.PreviewFailed -> state.entry
        is CountDialogState.Saved -> state.entry
        is CountDialogState.NoChange -> state.entry
        is CountDialogState.Unknown -> state.entry
        CountDialogState.Closed -> return
    }
    val unit = UnitNames.of(entry.unit)
    val refreshStatus = when (state) {
        is CountDialogState.Saved -> state.refreshStatus
        is CountDialogState.Unknown -> state.refreshStatus
        is CountDialogState.Refused -> if (state.metadataChanged) state.refreshStatus else null
        else -> null
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose(state.owner) },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text(I18n.s("实盘盘点", "Physical count")) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()).testTag("physical-count.dialog"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(countEntryLabel(entry), style = MaterialTheme.typography.titleMedium)
                when (state) {
                    is CountDialogState.Loading -> {
                        CircularProgressIndicator()
                        Text(I18n.s("正在读取最新库存及流水…", "Reading current stock and history…"))
                    }
                    is CountDialogState.Ready -> {
                        val before = state.preview.item.quantityCents
                        val target = state.countedCents
                        val recorded = "${fmtCountCents(before)} $unit"
                        Text(I18n.s("账面数量：$recorded", "Recorded stock: $recorded"),
                            modifier = Modifier.testTag("physical-count.recorded"))
                        OutlinedTextField(
                            value = state.input,
                            onValueChange = { onEdit(state.owner, it) },
                            label = { Text(I18n.s("实盘数量（绝对值）", "Actual counted quantity (absolute)")) },
                            modifier = Modifier.fillMaxWidth().testTag("physical-count.input"),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            isError = state.tooLong || (state.input.isNotEmpty() && target == null)
                        )
                        if (state.tooLong || (state.input.isNotEmpty() && target == null)) {
                            Text(I18n.s("请输入 0 到 999999，最多两位小数。", "Enter 0 to 999999, with at most two decimal places."),
                                color = MaterialTheme.colorScheme.error)
                        }
                        if (target != null) {
                            val difference = "${fmtCountCents(target - before, showPlus = true)} $unit"
                            val result = "${fmtCountCents(target)} $unit"
                            Text(I18n.s("盘点差额：$difference", "Count difference: $difference"),
                                modifier = Modifier.testTag("physical-count.difference"))
                            Text(I18n.s("确认后数量：$result", "Resulting stock: $result"),
                                modifier = Modifier.testTag("physical-count.result"))
                            if (target == before) Text(I18n.s("数量相同，不会写入调整流水。", "No difference; no adjustment record will be written."))
                        }
                        if (state.expiryIncrease) Text(refusalMessage(CountRefusal.EXPIRY_INCREASE),
                            color = MaterialTheme.colorScheme.error)
                        Text(I18n.s(
                            "只记录盘点差额，不计为普通入库或出库。实盘为 0 时保留商品和历史。不会修改保质期或其他商品信息。",
                            "Only the count difference is recorded, not ordinary inbound or outbound. A zero count keeps the item and history. Expiry and other item details are not changed."
                        ), style = MaterialTheme.typography.bodySmall)
                    }
                    is CountDialogState.Submitting -> {
                        CircularProgressIndicator()
                        Text(I18n.s("正在确认实盘调整，请等待结果…", "Confirming the count correction. Please wait…"))
                    }
                    is CountDialogState.Refused -> {
                        Text(refusalMessage(state.reason), color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("physical-count.refusal"))
                        if (state.metadataChanged) Text(I18n.s(
                            "分类或保质期已变更。请刷新库存、关闭此窗口并从库存重新打开盘点。",
                            "Category or expiry changed. Refresh inventory, close this window and reopen the count from inventory."
                        ))
                        if (state.reason == CountRefusal.STALE && state.previousCountCents != null) {
                            val previous = "${fmtCountCents(state.previousCountCents)} $unit"
                            Text(I18n.s("上次输入（未应用）：$previous", "Previous entry (not applied): $previous"))
                        }
                    }
                    is CountDialogState.PreviewFailed -> Text(I18n.s(
                        "无法读取库存及流水。未提交调整。请关闭后重新查看库存。",
                        "Stock and history could not be read. No adjustment was submitted. Close and check the inventory again."
                    ), color = MaterialTheme.colorScheme.error)
                    is CountDialogState.Saved -> {
                        val result = state.result
                        val before = fmtCountCents(result.beforeCents)
                        val after = fmtCountCents(result.afterCents)
                        val delta = fmtCountCents(result.afterCents - result.beforeCents, showPlus = true)
                        Text(I18n.s("实盘调整已保存", "Physical count correction saved"),
                            modifier = Modifier.testTag("physical-count.saved"))
                        Text("$before → $after $unit")
                        Text(I18n.s("调整：$delta $unit · 流水 #${result.recordId}",
                            "Adjustment: $delta $unit · Record #${result.recordId}"))
                        if (result.afterCents == 0L) Text(I18n.s("商品仍保留在已用完分区。", "The item is kept in Used up."))
                    }
                    is CountDialogState.NoChange -> Text(I18n.s(
                        "实盘与账面数量一致。未写入调整流水。",
                        "The count matches recorded stock. No adjustment record was written."
                    ), modifier = Modifier.testTag("physical-count.no-change"))
                    is CountDialogState.Unknown -> Text(I18n.s(
                        "无法确认调整是否已保存。请先核对当前库存和流水，再决定是否重新盘点。不会自动重试。",
                        "Whether the adjustment was saved could not be confirmed. Check current stock and history before counting again. It will not retry automatically."
                    ), color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("physical-count.unknown"))
                    CountDialogState.Closed -> Unit
                }
                when (refreshStatus) {
                    CountRefreshStatus.PENDING -> Text(I18n.s("正在只读刷新库存和统计…", "Refreshing inventory and stats (read only)…"))
                    CountRefreshStatus.SUPERSEDED -> Text(I18n.s("刷新请求已被其他操作取代，可只读重试。", "Another operation superseded this refresh. You can retry the read only."))
                    CountRefreshStatus.FAILED -> Text(I18n.s("刷新未完成。可重新读取，不会重新提交盘点。", "Refresh did not finish. You can read again without resubmitting the count."), color = MaterialTheme.colorScheme.error)
                    CountRefreshStatus.DONE -> Text(I18n.s("库存和统计已重新读取；请核对流水。", "Inventory and stats read again; check history."))
                    else -> Unit
                }
            }
        },
        confirmButton = {
            when (state) {
                is CountDialogState.Ready -> TextButton(
                    enabled = state.canConfirm, onClick = { onConfirm(state) },
                    modifier = Modifier.testTag("physical-count.confirm")
                ) { Text(I18n.s("确认实盘", "Confirm count")) }
                is CountDialogState.Refused -> if (state.reason == CountRefusal.STALE && !state.metadataChanged) {
                    TextButton(onClick = { onRecheck(state) }, modifier = Modifier.testTag("physical-count.recheck")) {
                        Text(I18n.s("重新核对", "Recheck"))
                    }
                } else Unit
                else -> Unit
            }
            if (refreshStatus == CountRefreshStatus.REQUIRED || refreshStatus == CountRefreshStatus.FAILED ||
                refreshStatus == CountRefreshStatus.SUPERSEDED ||
                (state is CountDialogState.Unknown && refreshStatus == CountRefreshStatus.DONE)) {
                TextButton(onClick = { onRefresh(state) }, modifier = Modifier.testTag("physical-count.refresh")) {
                    Text(I18n.s("只读刷新", "Refresh only"))
                }
            }
        },
        dismissButton = {
            if (!busy) TextButton(onClick = { onClose(state.owner) }, modifier = Modifier.testTag("physical-count.close")) {
                Text(if (state is CountDialogState.Ready || state is CountDialogState.Loading)
                    I18n.s("取消", "Cancel") else I18n.s("关闭", "Close"))
            }
        }
    )
}
