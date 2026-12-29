package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.RESTOCK_CONFIGURED_LIMIT
import cn.levanll.inventory.domain.RESTOCK_FIELD_BYTES
import cn.levanll.inventory.domain.RESTOCK_TOTAL_TEXT_BYTES
import cn.levanll.inventory.domain.RestockLevel
import cn.levanll.inventory.domain.RestockNeed
import cn.levanll.inventory.domain.RestockObservation
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.i18n.UnitNames

/** Stage A only: a local transient preview. No Intent, clipboard, files, DB or network. */
internal const val RESTOCK_SHARE_MAX_UTF8_BYTES = 32 * 1024
internal const val RESTOCK_SHARE_MAX_UTF16_BYTES = 32 * 1024

internal enum class RestockShareUnavailable { NOT_READY, EMPTY, INVALID, TOO_LARGE }

internal sealed interface RestockShareResult {
    class Unavailable(val reason: RestockShareUnavailable) : RestockShareResult
    class Ready internal constructor(val preview: RestockSharePreview) : RestockShareResult
}

/** No data-class-generated string that might inadvertently log the inventory text. */
internal class RestockSharePreview internal constructor(
    private val terminal: RestockDialogState.Terminal,
    private val previewEpoch: Any,
    val filter: RestockFilter,
    val language: Lang,
    val count: Int,
    val text: String,
    val disclosure: String
) {
    /** Rendering/consumption must still be gated by the real current route owner. */
    fun matches(current: RestockDialogState, selected: RestockFilter, lang: Lang, epoch: Any): Boolean =
        current === terminal && epoch === previewEpoch && selected == filter && lang == language
}

private fun localized(lang: Lang, zh: String, en: String): String =
    if (lang == Lang.ZH) zh else en

private fun filterLabel(lang: Lang, filter: RestockFilter): String = when (filter) {
    RestockFilter.ALL -> localized(lang, "全部", "All")
    RestockFilter.DEPLETED -> localized(lang, "已用完", "Depleted")
    RestockFilter.BELOW -> localized(lang, "低于阈值", "Below threshold")
    RestockFilter.AT_THRESHOLD -> localized(lang, "达到阈值", "At threshold")
}

private fun levelLabel(lang: Lang, level: RestockLevel): String = when (level) {
    RestockLevel.DEPLETED -> filterLabel(lang, RestockFilter.DEPLETED)
    RestockLevel.BELOW -> filterLabel(lang, RestockFilter.BELOW)
    RestockLevel.AT_THRESHOLD -> filterLabel(lang, RestockFilter.AT_THRESHOLD)
}

private fun restockShareCents(cents: Long): String {
    val fraction = (cents % 100).toInt()
    return when {
        fraction == 0 -> (cents / 100).toString()
        fraction % 10 == 0 -> "${cents / 100}.${fraction / 10}"
        else -> "${cents / 100}.${fraction.toString().padStart(2, '0')}"
    }
}

private class PreviewLimit : RuntimeException()
private class PreviewInvalid : RuntimeException()

/** Strict Unicode scalar handling: reject unpaired surrogate, never use replacement bytes. */
private inline fun forScalar(text: String, action: (Int) -> Unit) {
    var i = 0
    while (i < text.length) {
        val ch = text[i++]
        val cp = when {
            Character.isHighSurrogate(ch) -> {
                if (i >= text.length || !Character.isLowSurrogate(text[i])) throw PreviewInvalid()
                Character.toCodePoint(ch, text[i++])
            }
            Character.isLowSurrogate(ch) -> throw PreviewInvalid()
            else -> ch.code
        }
        action(cp)
    }
}

private fun utf8Width(cp: Int): Int = when {
    cp <= 0x7f -> 1
    cp <= 0x7ff -> 2
    cp <= 0xffff -> 3
    else -> 4
}

/** Escape row separators, controls and bidi formatting without changing ordinary Unicode. */
private fun mustEscape(cp: Int): Boolean =
    cp in 0x0..0x1f || cp in 0x7f..0x9f ||
        cp == 0x061c || cp == 0x200e || cp == 0x200f ||
        cp in 0x2028..0x202e || cp in 0x2066..0x206f || cp == 0xfeff

private class BoundedPreviewText {
    private val out = StringBuilder()
    private var bytes8 = 0
    private var bytes16 = 0

    private fun scalar(cp: Int) {
        val b8 = utf8Width(cp)
        val b16 = if (cp <= 0xffff) 2 else 4
        if (bytes8 > RESTOCK_SHARE_MAX_UTF8_BYTES - b8 ||
            bytes16 > RESTOCK_SHARE_MAX_UTF16_BYTES - b16) throw PreviewLimit()
        out.appendCodePoint(cp)
        bytes8 += b8
        bytes16 += b16
    }

    fun literal(text: String) = forScalar(text, ::scalar)

    fun field(text: String) {
        scalar('"'.code)
        forScalar(text) { cp ->
            when {
                cp == '\\'.code || cp == '"'.code -> {
                    scalar('\\'.code)
                    scalar(cp)
                }
                mustEscape(cp) -> literal("\\u" + cp.toString(16).padStart(4, '0'))
                else -> scalar(cp)
            }
        }
        scalar('"'.code)
    }

    override fun toString(): String = out.toString()
}

private fun fieldBytes(text: String, required: Boolean): Int {
    // Existing reader caps each UTF-8 field; enforce the same contract on input
    // before decoding/formatting. Length is an inexpensive early rejection.
    if (text.length > RESTOCK_FIELD_BYTES || (required && text.isBlank())) throw PreviewInvalid()
    var size = 0
    forScalar(text) { cp ->
        size += utf8Width(cp)
        if (size > RESTOCK_FIELD_BYTES) throw PreviewInvalid()
    }
    return size
}

private fun validRow(row: RestockNeed): Boolean =
    row.id > 0 && row.quantityCents >= 0 &&
        row.thresholdCents > 0 && row.quantityCents <= row.thresholdCents &&
        row.differenceCents == row.thresholdCents - row.quantityCents &&
        when (row.level) {
            RestockLevel.DEPLETED -> row.quantityCents == 0L
            RestockLevel.BELOW -> row.quantityCents > 0 && row.quantityCents < row.thresholdCents
            RestockLevel.AT_THRESHOLD -> row.quantityCents == row.thresholdCents
        }

internal fun prepareRestockSharePreview(
    current: RestockDialogState,
    filter: RestockFilter,
    lang: Lang,
    // Caller must retire this exact identity on filter/language/route change,
    // refresh, close, recreation, or preemption, including A→B→A changes.
    previewEpoch: Any
): RestockShareResult {
    val terminal = current as? RestockDialogState.Terminal
        ?: return RestockShareResult.Unavailable(RestockShareUnavailable.NOT_READY)
    val result = terminal.result as? RestockObservation.Ready
        ?: return RestockShareResult.Unavailable(RestockShareUnavailable.NOT_READY)
    if (result.needs.size > RESTOCK_CONFIGURED_LIMIT) {
        return RestockShareResult.Unavailable(RestockShareUnavailable.INVALID)
    }
    return try {
        // Snapshot the bounded list; numbers/strings in RestockNeed are immutable.
        // This does not read Room or recalculate stock; validate only existing data.
        val expectedCount = result.needs.size
        val needs = ArrayList<RestockNeed>(minOf(expectedCount, RESTOCK_CONFIGURED_LIMIT))
        for (need in result.needs) {
            if (needs.size == RESTOCK_CONFIGURED_LIMIT) throw PreviewInvalid()
            needs += need
        }
        if (needs.size != expectedCount || needs.map { it.id }.toSet().size != needs.size ||
            !needs.all(::validRow)) {
            return RestockShareResult.Unavailable(RestockShareUnavailable.INVALID)
        }
        var totalText = 0
        for (need in needs) {
            totalText += fieldBytes(need.name, true) + fieldBytes(need.spec, false) + fieldBytes(need.unit, true)
            if (totalText > RESTOCK_TOTAL_TEXT_BYTES) throw PreviewInvalid()
        }
        val rows = restockVisibleNeeds(needs, filter)
        if (rows.isEmpty()) return RestockShareResult.Unavailable(RestockShareUnavailable.EMPTY)
        val text = BoundedPreviewText().apply {
            literal(localized(lang, "补货核对清单（账面库存快照，不是采购建议或订单）\n",
                "Restock review (recorded stock snapshot, not purchasing advice or an order)\n"))
            literal(localized(lang, "筛选：", "Filter: "))
            literal(filterLabel(lang, filter))
            literal(localized(lang, "；共 ${rows.size} 条记录\n", "; ${rows.size} records\n"))
            rows.forEachIndexed { index, row ->
                literal("\n${index + 1}. ")
                field(row.name)
                if (row.spec.isNotEmpty()) {
                    literal(" / ")
                    field(row.spec)
                }
                literal("\n")
                literal(levelLabel(lang, row.level))
                literal(localized(lang, "；账面库存：", "; Recorded stock: "))
                literal(restockShareCents(row.quantityCents) + " ")
                field(UnitNames.of(row.unit, lang))
                literal(localized(lang, "；阈值：", "; Threshold: "))
                literal(restockShareCents(row.thresholdCents) + " ")
                field(UnitNames.of(row.unit, lang))
                literal(localized(lang, "；差额：", "; Shortfall: "))
                literal(restockShareCents(row.differenceCents) + " ")
                field(UnitNames.of(row.unit, lang))
                literal("\n")
            }
        }.toString()
        RestockShareResult.Ready(RestockSharePreview(
            terminal, previewEpoch, filter, lang, rows.size, text,
            localized(lang,
                "仅为本地账面库存快照，可能已过时。预览包含商品名称、规格、单位和库存数值；若以后选择分享到其他应用，该应用可能保留或上传这些信息。当前仅预览，不会发送。",
                "Local recorded-stock snapshot; it may be out of date. This preview contains item names, specifications, units and stock values. If later shared to another app, that app may retain or upload them. Preview only; nothing is sent.")
        ))
    } catch (_: PreviewLimit) {
        RestockShareResult.Unavailable(RestockShareUnavailable.TOO_LARGE)
    } catch (_: PreviewInvalid) {
        RestockShareResult.Unavailable(RestockShareUnavailable.INVALID)
    }
}
