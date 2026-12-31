package cn.levanll.inventory.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.levanll.inventory.data.dao.ItemWithCategory
import cn.levanll.inventory.domain.ItemJournalObservation
import cn.levanll.inventory.domain.JournalKind
import cn.levanll.inventory.domain.JournalBarcode
import cn.levanll.inventory.domain.JournalReason
import cn.levanll.inventory.domain.JournalRow
import cn.levanll.inventory.i18n.I18n
import java.util.TimeZone

/** Sibling of the existing card, never inside the stock/inbound click target. */
@Composable
internal fun ItemJournalEntryButton(item: ItemWithCategory, enabled: Boolean, onOpen: () -> Unit) {
    val label = if (item.spec.isBlank()) item.name else "${item.name} (${item.spec})"
    TextButton(
        onClick = onOpen,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .testTag("item-journal.open.${item.id}")
            .semantics {
                contentDescription = I18n.s("查看流水：$label，商品 #${item.id}", "History: $label, item #${item.id}")
            }
    ) {
        Text(I18n.s("查看流水", "History"), Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    }
}

/** One bounded, read-only journal. No click actions on records. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ItemJournalDialog(
    state: ItemJournalUiState.Owned,
    onReread: (ItemJournalUiState.Terminal) -> Unit,
    onClose: (ItemJournalRequest) -> Unit
) {
    val zone = remember(state.request) { TimeZone.getDefault() }
    // Exact read presentation owns the transient choice. New Loading/Terminal,
    // another item, or a disposed/hidden dialog never inherits this selection.
    val selection = remember(state) { mutableStateOf(JournalMovementFilter.ALL) }
    val terminal = state as? ItemJournalUiState.Terminal
    val canReread = terminal != null && when (terminal.result) {
        is ItemJournalObservation.Ready, ItemJournalObservation.Unsupported, ItemJournalObservation.ReadFailed -> true
        else -> false
    }
    Dialog(
        onDismissRequest = { onClose(state.request) },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.90f).testTag("item-journal.dialog"),
            shape = MaterialTheme.shapes.large
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Text(I18n.s("商品库存流水", "Item stock history"), style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth().testTag("item-journal.title"))
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag("item-journal.list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    when (state) {
                        is ItemJournalUiState.Loading -> item(key = "loading") {
                            Text(I18n.s("正在读取商品 #${state.request.itemId} 的流水…", "Reading records for item #${state.request.itemId}…"),
                                Modifier.fillMaxWidth().testTag("item-journal.loading"))
                        }
                        is ItemJournalUiState.Terminal -> when (val result = state.result) {
                            is ItemJournalObservation.Ready -> {
                                val item = result.currentItem
                                val filtered = filterJournalWindow(result.window, selection.value)
                                item(key = "current") {
                                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(I18n.s("当前商品信息（读取时）", "Current item information (when read)"),
                                            style = MaterialTheme.typography.titleMedium)
                                        Text(I18n.s("商品 #${item.id}", "Item #${item.id}"),
                                            Modifier.fillMaxWidth().testTag("item-journal.current.id"))
                                        Text(item.name, Modifier.fillMaxWidth().testTag("item-journal.current.name"))
                                        if (item.spec.isNotEmpty()) Text(
                                            I18n.s("当前规格：${item.spec}", "Current spec: ${item.spec}"),
                                            Modifier.fillMaxWidth().testTag("item-journal.current.spec"))
                                        Text(I18n.s("读取时账面库存：${formatJournalNumber(item.quantity)} ${item.unit}",
                                            "Recorded stock when read: ${formatJournalNumber(item.quantity)} ${item.unit}"),
                                            Modifier.fillMaxWidth().testTag("item-journal.current.quantity"))
                                        Text(I18n.s("读取时登记条码", "Recorded barcode (when read)"),
                                            Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium)
                                        when (val barcode = item.barcode) {
                                            JournalBarcode.NotRecorded -> Text(
                                                I18n.s("未登记", "Not recorded"),
                                                Modifier.fillMaxWidth().testTag("item-journal.current.barcode.missing"))
                                            JournalBarcode.Unavailable -> Text(
                                                I18n.s("本次无法完整安全展示登记条码。", "The recorded barcode cannot be fully displayed safely in this read."),
                                                Modifier.fillMaxWidth().testTag("item-journal.current.barcode.unavailable"))
                                            is JournalBarcode.Displayable -> {
                                                Text(barcode.value, Modifier.fillMaxWidth().testTag("item-journal.current.barcode.value"),
                                                    fontFamily = FontFamily.Monospace)
                                                Text(I18n.s("本机记录，不证明实物条码或唯一归属。",
                                                    "Local record only; not proof of the physical barcode or unique ownership."),
                                                    Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                                item(key = "scope") {
                                    Text(I18n.s("最多显示最近 50 条库存流水；历史单位未记录。以下是记录字段，不是重算余额。",
                                        "Up to 50 latest stock records; historical units were not recorded. These are recorded fields, not a reconstructed balance."),
                                        Modifier.fillMaxWidth().testTag("item-journal.scope"),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (result.window.hasOlderMatchingRecordObserved) item(key = "older") {
                                    Text(I18n.s("本次读取发现更早记录，未显示。", "Older records found in this read, not shown."),
                                        Modifier.fillMaxWidth().testTag("item-journal.older"))
                                }
                                item(key = "movement-filter") {
                                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(I18n.s("筛选本次已读取流水", "Filter records from this read"),
                                            Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleSmall)
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            JournalMovementFilter.entries.forEach { filter ->
                                                FilterChip(
                                                    selected = selection.value == filter,
                                                    onClick = { selection.value = filter },
                                                    modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
                                                        .testTag("item-journal.filter.${filter.tag}"),
                                                    label = { Text(journalFilterLabel(filter)) }
                                                )
                                            }
                                        }
                                        Text(I18n.s("显示 ${filtered.rows.size} / ${filtered.loadedCount} 条本次读取的流水",
                                            "Showing ${filtered.rows.size} of ${filtered.loadedCount} records from this read"),
                                            Modifier.fillMaxWidth().testTag("item-journal.filter.count"),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                if (result.window.rows.isEmpty()) item(key = "empty") {
                                    Text(I18n.s("本次读取未找到此商品流水。", "No records found for this item in this read."),
                                        Modifier.fillMaxWidth().testTag("item-journal.empty"))
                                }
                                if (result.window.rows.isNotEmpty() && filtered.rows.isEmpty()) item(key = "filtered-empty") {
                                    Text(I18n.s("本次读取的流水中没有符合筛选的记录；更早记录可能未读取。",
                                        "No matching records in this read; older records may not have been loaded."),
                                        Modifier.fillMaxWidth().testTag("item-journal.filter.empty"))
                                }
                                items(filtered.rows, key = { it.id }) { row ->
                                    ItemJournalRecord(row, zone)
                                }
                            }
                            ItemJournalObservation.InvalidTarget, ItemJournalObservation.MissingItem,
                            ItemJournalObservation.DeletedItem, ItemJournalObservation.Unsupported,
                            ItemJournalObservation.ReadFailed -> item(key = "unavailable") {
                                val message = when (result) {
                                    ItemJournalObservation.MissingItem -> I18n.s("未找到此商品。", "This item could not be found.")
                                    ItemJournalObservation.DeletedItem -> I18n.s("此商品已删除。", "This item is deleted.")
                                    ItemJournalObservation.Unsupported -> I18n.s("无法安全显示此商品的流水。", "This item's records cannot be displayed safely.")
                                    ItemJournalObservation.ReadFailed -> I18n.s("未能读取此商品的流水。", "Could not read this item's records.")
                                    else -> I18n.s("此商品不可用。", "This item is unavailable.")
                                }
                                Text(message, Modifier.fillMaxWidth().testTag("item-journal.unavailable"))
                            }
                        }
                    }
                }
                if (canReread && terminal != null) TextButton(
                    onClick = { onReread(terminal) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("item-journal.reread")
                ) {
                    Text(if (terminal.result is ItemJournalObservation.Ready) I18n.s("重新读取", "Read again") else I18n.s("重试", "Retry"),
                        Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                }
                TextButton(
                    onClick = { onClose(state.request) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("item-journal.close")
                ) { Text(I18n.s("关闭", "Close"), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
            }
        }
    }
}

private fun journalFilterLabel(filter: JournalMovementFilter): String = when (filter) {
    JournalMovementFilter.ALL -> I18n.s("全部", "All")
    JournalMovementFilter.INBOUND -> I18n.s("入库", "Inbound")
    JournalMovementFilter.OUTBOUND -> I18n.s("出库", "Outbound")
    JournalMovementFilter.ADJUSTMENT -> I18n.s("调整", "Adjustment")
    JournalMovementFilter.UNKNOWN -> I18n.s("未知", "Unknown")
}

@Composable
private fun ItemJournalRecord(row: JournalRow, zone: TimeZone) {
    val kind = when (row.kind) {
        JournalKind.IN -> I18n.s("入库", "Inbound")
        JournalKind.OUT -> I18n.s("出库", "Outbound")
        JournalKind.ADJUST -> I18n.s("调整", "Adjustment")
        JournalKind.UNKNOWN -> I18n.s("未知", "Unknown")
    }
    val reason = when (row.reason) {
        JournalReason.NONE -> I18n.s("未记录", "Not recorded")
        JournalReason.MANUAL -> I18n.s("手动", "Manual")
        JournalReason.COUNT -> I18n.s("实盘", "Physical count")
        JournalReason.REVERT -> I18n.s("撤销", "Reversal")
        JournalReason.UNKNOWN -> I18n.s("未知", "Unknown")
    }
    val time = when (val formatted = formatJournalTime(row.createdAt, zone)) {
        is JournalTimeText.Local -> I18n.s("记录时间：${formatted.value}", "Recorded time: ${formatted.value}")
        is JournalTimeText.RawEpochMillis -> I18n.s("记录时间（原始纪元毫秒）：${formatted.value}",
            "Recorded time (raw epoch ms): ${formatted.value}")
    }
    Column(Modifier.fillMaxWidth().testTag("item-journal.record.${row.id}"),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HorizontalDivider()
        Text(I18n.s("流水 #${row.id}", "Record #${row.id}"), Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.titleSmall)
        Text(time, Modifier.fillMaxWidth())
        Text(I18n.s("记录类型：$kind", "Recorded kind: $kind"), Modifier.fillMaxWidth())
        Text(I18n.s("记录原因：$reason", "Recorded reason: $reason"), Modifier.fillMaxWidth())
        Text(I18n.s("变动前：${formatJournalNumber(row.before)}", "Before: ${formatJournalNumber(row.before)}"), Modifier.fillMaxWidth())
        Text(I18n.s("记录变动：${formatJournalNumber(row.delta)}", "Recorded change: ${formatJournalNumber(row.delta)}"), Modifier.fillMaxWidth())
        Text(I18n.s("变动后：${formatJournalNumber(row.after)}", "After: ${formatJournalNumber(row.after)}"), Modifier.fillMaxWidth())
        row.recordedReversalReferenceId?.let { ref ->
            Text(I18n.s("记录的撤销引用 #$ref（未核实）", "Recorded reversal reference #$ref (not verified)"),
                Modifier.fillMaxWidth())
        }
    }
}
