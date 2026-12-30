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
import cn.levanll.inventory.domain.ExpiryReviewBand
import cn.levanll.inventory.domain.ExpiryReviewObservation
import cn.levanll.inventory.domain.ExpiryReviewTiming
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.UnitNames

// A field may contain 4096 bytes, including many line breaks. Never place that
// unbounded display height into a single lazy item. Explicit previews preserve
// record identity without pretending the full field is available in this view.
internal data class ExpiryReviewTextPreview(val text: String, val incomplete: Boolean)

internal fun expiryReviewTextPreview(value: String): ExpiryReviewTextPreview {
    val limit = 24
    val out = StringBuilder()
    var offset = 0
    var count = 0
    var changed = false
    while (offset < value.length && count < limit) {
        val cp = Character.codePointAt(value, offset)
        offset += Character.charCount(cp)
        count++
        val type = Character.getType(cp)
        if (Character.isISOControl(cp) || type == Character.FORMAT.toInt() ||
            type == Character.LINE_SEPARATOR.toInt() || type == Character.PARAGRAPH_SEPARATOR.toInt()) {
            out.append('\uFFFD')
            changed = true
        } else out.appendCodePoint(cp)
    }
    return ExpiryReviewTextPreview(out.toString(), changed || offset < value.length)
}

internal enum class ExpiryReviewRelative { EXPIRED_UNDER_DAY, EXPIRED_DAYS, AT_EXPIRY, FUTURE_UNDER_DAY, FUTURE_DAYS }

internal fun expiryReviewRelative(timing: ExpiryReviewTiming, asOfMillis: Long): ExpiryReviewRelative =
    when {
        timing.band == ExpiryReviewBand.EXPIRED && timing.wholeDays == 0L -> ExpiryReviewRelative.EXPIRED_UNDER_DAY
        timing.band == ExpiryReviewBand.EXPIRED -> ExpiryReviewRelative.EXPIRED_DAYS
        timing.expiryAtMillis == asOfMillis -> ExpiryReviewRelative.AT_EXPIRY
        timing.wholeDays == 0L -> ExpiryReviewRelative.FUTURE_UNDER_DAY
        else -> ExpiryReviewRelative.FUTURE_DAYS
    }

@Composable
internal fun ExpiryReviewDialog(
    state: RestockDialogState,
    onRefresh: (RestockDialogState.ExpiryTerminal) -> Unit,
    onClose: (Any) -> Unit
) {
    val owner = when (state) {
        is RestockDialogState.ExpiryLoading -> state.owner
        is RestockDialogState.ExpiryTerminal -> state.owner
        else -> return
    }
    val terminal = state as? RestockDialogState.ExpiryTerminal
    // Each terminal instance is one completed read. Even a refresh with the
    // same dialog owner starts a new selection; old callbacks retain only old state.
    val selection = remember(terminal) { mutableStateOf(ExpiryReviewFilter.ALL) }
    val chosen = selection.value
    Dialog(
        onDismissRequest = { onClose(owner) },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.90f).testTag("expiry.review.dialog"),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(I18n.s("临期清单", "Expiry review"), modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.titleLarge)
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag("expiry.review.list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item(key = "scope") {
                        ReviewText(I18n.s("本地库存快照，不受搜索或分类筛选影响。",
                            "Local inventory snapshot, regardless of search or category filters."), "scope")
                    }
                    item(key = "eligibility") {
                        ReviewText(I18n.s("仅显示未删除、库存为正且已启用保质期的有效记录。",
                            "Shows only valid non-deleted records with positive stock and expiry enabled."), "eligibility")
                    }
                    item(key = "invalid") {
                        ReviewText(I18n.s("待检查候选记录异常或超限时，清单不可用，不显示部分结果。",
                            "Invalid or excessive candidate data makes the review unavailable, with no partial results."), "invalid")
                    }
                    item(key = "window") {
                        ReviewText(I18n.s("按每满 24 小时计一天，包含已过期及剩余整天数不超过 7 的记录（不足 8 天）。",
                            "Whole 24-hour days: includes expired records and those with 7 or fewer whole days left (less than 8 days)."), "window")
                    }
                    item(key = "safety") {
                        ReviewText(I18n.s("仅依据录入日期，不代表商品实际安全状况。",
                            "Based only on entered dates. It does not establish whether an item is safe."), "safety")
                    }
                    item(key = "preview") {
                        ReviewText(I18n.s("长文字或控制字符仅显示预览，不显示完整字段。记录编号用于区分商品。",
                            "Long text or control characters are shown as previews, not full field text. Record IDs distinguish items."), "preview")
                    }
                    when (val result = terminal?.result) {
                        null -> item(key = "loading") {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                CircularProgressIndicator()
                                ReviewText(I18n.s("正在读取临期清单…", "Reading expiry review…"), "loading")
                            }
                        }
                        is ExpiryReviewObservation.Ready -> {
                            item(key = "asof") {
                                ReviewText(I18n.s("以下天数以本次读取时刻为准，不会自动更新。",
                                    "Days are relative to the time of this read, not updated live."), "asof")
                            }
                            item(key = "ready") {
                                ReviewText(if (result.entries.isEmpty()) I18n.s(
                                    "本次完整检查未发现符合清单条件且在时间范围内的记录。",
                                    "This complete check found no eligible records in the time window."
                                ) else I18n.s("共 ${result.entries.size} 条记录", "${result.entries.size} records"),
                                    if (result.entries.isEmpty()) "empty" else "ready")
                            }
                            val visible = expiryReviewVisibleEntries(result.entries, chosen)
                            val originalOrdinals = result.entries.mapIndexed { index, entry -> entry.id to index + 1 }.toMap()
                            item(key = "filter-count") {
                                ReviewText(I18n.s("显示 ${visible.size} / ${result.entries.size} 条记录",
                                    "Showing ${visible.size} of ${result.entries.size} records"), "filter.count")
                            }
                            if (result.entries.isNotEmpty()) {
                                item(key = "filter-heading") {
                                    ReviewText(I18n.s("按状态查看", "Filter by recorded status"), "filter.heading", title = true)
                                }
                                ExpiryReviewFilter.entries.forEach { option ->
                                    item(key = "filter-${option.name}") {
                                        ExpiryReviewFilterOption(
                                            option, expiryReviewFilterCount(result.entries, option),
                                            selected = chosen == option, onClick = { selection.value = option }
                                        )
                                    }
                                }
                                if (visible.isEmpty()) {
                                    item(key = "filter-empty") {
                                        ReviewText(I18n.s("本次清单中没有该状态的记录。",
                                            "No records with this status in this review."), "filter.empty")
                                    }
                                }
                            } else {
                                item(key = "filter-empty-counts") {
                                    ReviewText(I18n.s("已过期 0 · 紧急临期 0 · 临期 0",
                                        "Expired 0 · Urgent 0 · Expiring soon 0"), "filter.zeroCounts")
                                }
                            }
                            visible.forEach { entry ->
                                val id = entry.id
                                val name = expiryReviewTextPreview(entry.name)
                                val spec = expiryReviewTextPreview(entry.spec)
                                val unit = expiryReviewTextPreview(UnitNames.of(entry.unit))
                                item(key = "$id-id") {
                                    val ordinal = originalOrdinals.getValue(id)
                                    ReviewText(I18n.s("第 $ordinal 条 · 编号 $id", "Record $ordinal · ID $id"),
                                        "item.$id", title = true)
                                }
                                item(key = "$id-name-label") { PreviewLabel(I18n.s("名称", "Name"), name, "name.$id") }
                                item(key = "$id-name") { ReviewText(name.text, "name.$id") }
                                if (entry.spec.isNotEmpty()) {
                                    item(key = "$id-spec-label") { PreviewLabel(I18n.s("规格", "Specification"), spec, "spec.$id") }
                                    item(key = "$id-spec") { ReviewText(spec.text, "spec.$id") }
                                }
                                item(key = "$id-quantity") {
                                    ReviewText(I18n.s("账面库存：${fmtRestockCents(entry.quantityCents)}",
                                        "Recorded stock: ${fmtRestockCents(entry.quantityCents)}"), "quantity.$id")
                                }
                                item(key = "$id-unit-label") { PreviewLabel(I18n.s("单位", "Unit"), unit, "unit.$id") }
                                item(key = "$id-unit") { ReviewText(unit.text, "unit.$id") }
                                item(key = "$id-band") {
                                    val band = when (entry.timing.band) {
                                        ExpiryReviewBand.EXPIRED -> I18n.s("已过期", "Expired")
                                        ExpiryReviewBand.URGENT -> I18n.s("紧急临期（不超过 3 个整天）", "Urgent (3 or fewer whole days left)")
                                        ExpiryReviewBand.SOON -> I18n.s("临期（4–7 个整天）", "Expiring soon (4–7 whole days left)")
                                        ExpiryReviewBand.OUTSIDE_WINDOW -> I18n.s("不在临期范围内", "Outside the review window")
                                    }
                                    ReviewText(band, "band.$id")
                                }
                                item(key = "$id-timing") {
                                    val days = entry.timing.wholeDays
                                    val label = when (expiryReviewRelative(entry.timing, result.asOfMillis)) {
                                        ExpiryReviewRelative.EXPIRED_UNDER_DAY -> I18n.s("已过期不到 1 天", "Expired less than 1 day ago")
                                        ExpiryReviewRelative.EXPIRED_DAYS -> I18n.s("已过期 $days 个整天", "Expired $days whole days ago")
                                        ExpiryReviewRelative.AT_EXPIRY -> I18n.s("读取时恰好到期，尚未过期", "At expiry time when read; not yet expired")
                                        ExpiryReviewRelative.FUTURE_UNDER_DAY -> I18n.s("未过期，剩余不到 1 天", "Not expired; less than 1 day left")
                                        ExpiryReviewRelative.FUTURE_DAYS -> I18n.s("剩余 $days 个整天", "$days whole days left")
                                    }
                                    ReviewText(label, "timing.$id")
                                }
                            }
                        }
                        else -> {
                            item(key = "unavailable") {
                                ReviewText(I18n.s("无法完整显示临期清单。", "Complete expiry review unavailable."), "unavailable")
                            }
                            when (result) {
                                ExpiryReviewObservation.TooManyConfigured -> {
                                    item(key = "cap") {
                                        ReviewText(I18n.s("未删除的待检查候选记录超过 500 条。", "More than 500 non-deleted candidate records."), "cap")
                                    }
                                    item(key = "cap-scope1") {
                                        ReviewText(I18n.s("候选包含启用保质期或启用状态异常、且库存非零或数量异常的记录。",
                                            "Candidates have enabled or invalid expiry settings and nonzero or invalid quantity."), "cap.scope1")
                                    }
                                    item(key = "cap-scope2") {
                                        ReviewText(I18n.s("包含尚未临期的候选；并非有 500 条临期记录。",
                                            "Includes future candidates; this is not a count of 500 due records."), "cap.scope2")
                                    }
                                }
                                ExpiryReviewObservation.TooMuchText -> item(key = "text-limit") {
                                    ReviewText(I18n.s("候选记录文字超出安全读取总量。",
                                        "Candidate text exceeds the safe total read limit."), "text.limit")
                                }
                                ExpiryReviewObservation.Unsupported -> item(key = "unsupported") {
                                    ReviewText(I18n.s("候选记录有异常或无法识别的数据。",
                                        "Candidate records contain unsupported or invalid data."), "unsupported")
                                }
                                ExpiryReviewObservation.ReadFailed -> item(key = "read-failed") {
                                    ReviewText(I18n.s("读取失败，可手动刷新。", "Read failed. Refresh manually."), "read.failed")
                                }
                                is ExpiryReviewObservation.Ready -> error("unexpected_ready")
                            }
                        }
                    }
                }
                if (terminal != null) {
                    TextButton(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("expiry.review.refresh"),
                        onClick = { onRefresh(terminal) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(I18n.s("刷新", "Refresh"), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                    }
                }
                TextButton(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("expiry.review.close"),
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
private fun ExpiryReviewFilterOption(
    option: ExpiryReviewFilter, count: Int, selected: Boolean, onClick: () -> Unit
) {
    val label = when (option) {
        ExpiryReviewFilter.ALL -> I18n.s("全部 · $count", "All · $count")
        ExpiryReviewFilter.EXPIRED -> I18n.s("已过期 · $count", "Expired · $count")
        ExpiryReviewFilter.URGENT -> I18n.s("紧急临期（≤3 整天）· $count", "Urgent (≤3 whole days) · $count")
        ExpiryReviewFilter.SOON -> I18n.s("临期（4–7 整天）· $count", "Expiring soon (4–7 whole days) · $count")
    }
    Box(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .testTag("expiry.review.filter." + option.name.lowercase(java.util.Locale.ROOT))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        // Keep actual measured layout available without retaining text layout or state.
        Text(label, textAlign = TextAlign.Center, onTextLayout = {},
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ReviewText(text: String, tag: String, title: Boolean = false) {
    Text(text, modifier = Modifier.fillMaxWidth().testTag("expiry.review.$tag"),
        style = if (title) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
}

@Composable
private fun PreviewLabel(label: String, preview: ExpiryReviewTextPreview, tag: String) {
    ReviewText(if (preview.incomplete) I18n.s("$label（非完整原文）", "$label (incomplete preview)") else label,
        "$tag.label")
}
