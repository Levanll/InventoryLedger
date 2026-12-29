package cn.levanll.inventory.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.levanll.inventory.domain.RestockLevel
import cn.levanll.inventory.domain.RestockNeed
import cn.levanll.inventory.domain.RestockObservation
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.UnitNames

@Composable
internal fun RestockDialog(
    state: RestockDialogState,
    onRefresh: (RestockDialogState.Terminal) -> Unit,
    onClose: (Any) -> Unit,
    shareRoute: RestockShareDialogRoute? = null,
    onPrepareShare: (RestockShareDialogRoute, Any) -> Unit = { _, _ -> },
    onShare: (RestockShareDialogRoute, RestockSharePane.Preview) -> Unit = { _, _ -> }
) {
    val owner = when (state) {
        RestockDialogState.Closed, is RestockDialogState.ExpiryLoading, is RestockDialogState.ExpiryTerminal -> return
        is RestockDialogState.Loading -> state.owner
        is RestockDialogState.Terminal -> state.owner
    }
    val terminal = state as? RestockDialogState.Terminal
    // Exact completed read identity. Refresh/new owner resets All; a stale
    // option callback can only change its detached selection instance.
    val selection = remember(terminal) { mutableStateOf(RestockFilter.ALL) }
    val route = shareRoute?.takeIf { it.terminal === terminal }
    val chosen = route?.filter ?: selection.value
    val selectionTicket = route?.selectionTicket()
    val pane = route?.visiblePane() ?: RestockSharePane.ListView
    Dialog(
        onDismissRequest = { onClose(owner) },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.90f).testTag("restock.dialog"),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    I18n.s("补货清单", "Restock needs"),
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.titleLarge
                )
                // Only list content scrolls. Close and Refresh stay outside the bounded viewport.
                // Give every label its actual available width rather than shrink-wrapping
                // the text measurement; preserve natural wrapping and font scale.
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag("restock.list"),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (pane is RestockSharePane.Preview && route != null) {
                        item(key = "share-title") {
                            Text(I18n.s("分享文本预览", "Preview share text"),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.fillMaxWidth().testTag("restock.share.title"))
                        }
                        item(key = "share-disclosure") {
                            Text(pane.model.disclosure, modifier = Modifier.fillMaxWidth()
                                .testTag("restock.share.disclosure"))
                        }
                        item(key = "share-payload") {
                            Text(pane.model.text, modifier = Modifier.fillMaxWidth().testTag("restock.share.payload"))
                        }
                        item(key = "share-confirm") {
                            TextButton(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("restock.share.confirm"),
                                onClick = { onShare(route, pane) }
                            ) { Text(I18n.s("打开系统分享菜单", "Open system share menu"), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
                        }
                        item(key = "share-cancel") {
                            TextButton(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("restock.share.cancel"),
                                onClick = { route.cancelPreview(pane) }
                            ) { Text(I18n.s("返回清单", "Back to list"), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
                        }
                    } else {
                    item(key = "scope") {
                        Text(
                            I18n.s(
                                "账面库存的本地快照，不受当前搜索或分类筛选影响。只检查未删除且启用正数阈值的商品，包括保留的已用完商品。不是采购建议。",
                                "Local snapshot of recorded stock, independent of search or category filters. It checks non-deleted items with a positive threshold, including retained depleted items. Not purchasing advice."
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.fillMaxWidth().testTag("restock.scope")
                        )
                    }
                    when (val result = terminal?.result) {
                        null -> item(key = "loading") {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator()
                                Text(I18n.s("正在读取补货清单…", "Reading restock needs…"),
                                    modifier = Modifier.fillMaxWidth().testTag("restock.loading"))
                            }
                        }
                        is RestockObservation.Ready -> {
                            item(key = "ready") {
                                Text(
                                    if (result.needs.isEmpty()) I18n.s(
                                        "没有商品处于已设置阈值或以下。",
                                        "No items are at or below their configured thresholds."
                                    ) else I18n.s("共 ${result.needs.size} 条商品记录", "${result.needs.size} item records"),
                                    modifier = Modifier.fillMaxWidth().testTag(if (result.needs.isEmpty()) "restock.empty" else "restock.ready")
                                )
                            }
                            val visible = restockVisibleNeeds(result.needs, chosen)
                            item(key = "filter-count") {
                                Text(I18n.s("显示 ${visible.size} / ${result.needs.size} 条商品记录",
                                    "Showing ${visible.size} of ${result.needs.size} item records"),
                                    modifier = Modifier.fillMaxWidth().testTag("restock.filter.count"))
                            }
                            if (result.needs.isNotEmpty()) {
                                item(key = "filter-heading") {
                                    Text(I18n.s("按账面库存状态查看", "Filter by recorded stock status"),
                                        modifier = Modifier.fillMaxWidth().testTag("restock.filter.heading"),
                                        style = MaterialTheme.typography.titleMedium)
                                }
                                RestockFilter.entries.forEach { option ->
                                    item(key = "filter-${option.name}") {
                                        RestockFilterOption(option, restockFilterCount(result.needs, option),
                                            selected = chosen == option, onClick = {
                                                if (route != null && terminal != null && selectionTicket != null) route.select(terminal, selectionTicket, option)
                                                else selection.value = option
                                            })
                                    }
                                }
                                if (visible.isEmpty()) {
                                    item(key = "filter-empty") {
                                        Text(I18n.s("本次清单中没有该状态的商品记录。",
                                            "No item records with this status in this review."),
                                            modifier = Modifier.fillMaxWidth().testTag("restock.filter.empty"))
                                    }
                                }
                            } else {
                                item(key = "filter-zero-counts") {
                                    Text(I18n.s("已用完 0 · 低于阈值 0 · 达到阈值 0",
                                        "Depleted 0 · Below threshold 0 · At threshold 0"),
                                        modifier = Modifier.fillMaxWidth().testTag("restock.filter.zeroCounts"))
                                }
                            }
                            if (route != null && visible.isNotEmpty()) {
                                item(key = "share-prepare") {
                                    TextButton(
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("restock.share.prepare"),
                                        onClick = { if (selectionTicket != null) onPrepareShare(route, selectionTicket) }
                                    ) { Text(I18n.s("预览分享文本", "Preview share text"), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
                                }
                                when (pane) {
                                    is RestockSharePane.Blocked -> item(key = "share-blocked") {
                                        Text(when (pane.reason) {
                                            RestockShareUnavailable.TOO_LARGE -> I18n.s("清单过长，无法完整预览。请缩小筛选范围。", "The list is too large for a complete preview. Narrow the filter.")
                                            RestockShareUnavailable.INVALID -> I18n.s("清单包含无法预览的数据。", "The list contains unsupported preview data.")
                                            RestockShareUnavailable.EMPTY -> I18n.s("当前筛选没有记录。", "No records in the current filter.")
                                            RestockShareUnavailable.NOT_READY -> I18n.s("清单尚未就绪。", "The list is not ready.")
                                        }, modifier = Modifier.fillMaxWidth().testTag("restock.share.blocked"))
                                    }
                                    RestockSharePane.LaunchFailed -> item(key = "share-failed") {
                                        Text(I18n.s("无法打开系统分享菜单，未确认任何发送。", "Could not open the system share menu; no sending was confirmed."),
                                            modifier = Modifier.fillMaxWidth().testTag("restock.share.failed"))
                                    }
                                    else -> Unit
                                }
                            }
                            items(visible, key = { it.id }) { need -> RestockNeedRow(need) }
                        }
                        else -> item(key = "unavailable") {
                            Text(restockUnavailable(result), color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.fillMaxWidth().testTag("restock.unavailable"))
                        }
                    }
                    }
                }
                if (terminal != null) {
                    TextButton(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("restock.refresh"),
                        onClick = { onRefresh(terminal) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(I18n.s("刷新", "Refresh"), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                    }
                }
                TextButton(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("restock.close"),
                    onClick = { onClose(owner) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(I18n.s("关闭", "Close"), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun RestockFilterOption(
    option: RestockFilter, count: Int, selected: Boolean, onClick: () -> Unit
) {
    val label = when (option) {
        RestockFilter.ALL -> I18n.s("全部 · $count", "All · $count")
        RestockFilter.DEPLETED -> I18n.s("已用完 · $count", "Depleted · $count")
        RestockFilter.BELOW -> I18n.s("低于阈值 · $count", "Below threshold · $count")
        RestockFilter.AT_THRESHOLD -> I18n.s("达到阈值 · $count", "At threshold · $count")
    }
    Box(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .testTag("restock.filter." + option.name.lowercase(java.util.Locale.ROOT))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, textAlign = TextAlign.Center, onTextLayout = {},
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun restockUnavailable(result: RestockObservation): String = when (result) {
    RestockObservation.TooManyConfigured -> I18n.s(
        "未删除且配置了阈值或阈值异常的记录超过 500 条。无法完整显示清单。",
        "More than 500 non-deleted records have a configured or invalid threshold. The complete list cannot be shown."
    )
    RestockObservation.TooMuchText -> I18n.s(
        "商品文字数据超出安全读取上限。无法完整显示清单。",
        "Item text exceeds the safe read limit. The complete list cannot be shown."
    )
    RestockObservation.Unsupported -> I18n.s(
        "现有库存数据超限或无法识别。无法完整显示清单。",
        "Current stock data contains unsupported values or exceeds safe limits. The complete list cannot be shown."
    )
    RestockObservation.ReadFailed -> I18n.s(
        "无法读取补货清单。请手动刷新。",
        "Could not read restock needs. Refresh manually."
    )
    is RestockObservation.Ready -> error("restock_not_unavailable")
}

@Composable
private fun RestockNeedRow(need: RestockNeed) {
    val unit = UnitNames.of(need.unit)
    val quantity = fmtRestockCents(need.quantityCents)
    val threshold = fmtRestockCents(need.thresholdCents)
    val deficit = fmtRestockCents(need.differenceCents)
    val level = when (need.level) {
        RestockLevel.DEPLETED -> I18n.s("已用完", "Depleted")
        RestockLevel.BELOW -> I18n.s("低于阈值", "Below threshold")
        RestockLevel.AT_THRESHOLD -> I18n.s("达到阈值", "At threshold")
    }
    Column(
        modifier = Modifier.fillMaxWidth().testTag("restock.item.${need.id}"),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(need.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth().testTag("restock.name.${need.id}"))
        if (need.spec.isNotEmpty()) {
            Text(need.spec, modifier = Modifier.fillMaxWidth().testTag("restock.spec.${need.id}"))
        }
        Text(level, modifier = Modifier.fillMaxWidth().testTag("restock.level.${need.id}"))
        Text(I18n.s("账面库存：$quantity $unit", "Recorded stock: $quantity $unit"),
            modifier = Modifier.fillMaxWidth().testTag("restock.quantity.${need.id}"))
        Text(I18n.s("库存阈值：$threshold $unit", "Stock threshold: $threshold $unit"),
            modifier = Modifier.fillMaxWidth().testTag("restock.threshold.${need.id}"))
        Text(I18n.s("与阈值差额：$deficit $unit", "Shortfall to threshold: $deficit $unit"),
            modifier = Modifier.fillMaxWidth().testTag("restock.difference.${need.id}"))
    }
}
