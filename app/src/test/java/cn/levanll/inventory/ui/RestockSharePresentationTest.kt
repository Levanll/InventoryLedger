package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.RestockLevel
import cn.levanll.inventory.domain.RestockNeed
import cn.levanll.inventory.domain.RestockObservation
import cn.levanll.inventory.i18n.Lang
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestockSharePresentationTest {
    private fun need(
        id: Long, name: String, spec: String = "", unit: String = "件",
        quantity: Long = 100, threshold: Long = 250
    ) = RestockNeed(id, name, spec, unit, quantity, threshold, threshold - quantity,
        when {
            quantity == 0L -> RestockLevel.DEPLETED
            quantity < threshold -> RestockLevel.BELOW
            else -> RestockLevel.AT_THRESHOLD
        })
    private fun terminal(vararg rows: RestockNeed) =
        RestockDialogState.Terminal(Any(), RestockObservation.Ready(rows.toList()))

    private fun preview(
        state: RestockDialogState, filter: RestockFilter = RestockFilter.ALL,
        language: Lang = Lang.EN, epoch: Any = Any()
    ) = (prepareRestockSharePreview(state, filter, language, epoch) as RestockShareResult.Ready).preview

    private fun unavailable(
        state: RestockDialogState, filter: RestockFilter = RestockFilter.ALL,
        language: Lang = Lang.EN
    ) = (prepareRestockSharePreview(state, filter, language, Any()) as RestockShareResult.Unavailable).reason

    @Test fun exactSelectedTextAndStableRowsNotOrders() {
        val rows = listOf(
            need(945611L, "Rice", "500g", "袋", 0, 200),
            need(945612L, "Oil", "1 L", "瓶", 200, 200),
            need(945613L, "Rice", "1kg", "袋", 125, 250),
            need(945614L, "Rice", "500g", "袋", 0, 200)
        )
        val state = RestockDialogState.Terminal(Any(), RestockObservation.Ready(rows))
        val result = preview(state, RestockFilter.DEPLETED)
        val expected = "Restock review (recorded stock snapshot, not purchasing advice or an order)\n" +
            "Filter: Depleted; 2 records\n\n" +
            "1. \"Rice\" / \"500g\"\n" +
            "Depleted; Recorded stock: 0 \"bag\"; Threshold: 2 \"bag\"; Shortfall: 2 \"bag\"\n\n" +
            "2. \"Rice\" / \"500g\"\n" +
            "Depleted; Recorded stock: 0 \"bag\"; Threshold: 2 \"bag\"; Shortfall: 2 \"bag\"\n"
        assertEquals(expected, result.text)
        assertEquals(2, result.count)
        assertFalse(result.text.contains("945611"))
        assertFalse(result.text.contains("Oil"))
        assertTrue(result.disclosure.contains("may retain or upload"))
        assertTrue(result.disclosure.contains("nothing is sent"))
        assertFalse(result.toString().contains("Rice"))
        val all = preview(state)
        assertTrue(all.text.indexOf("\"Oil\"") < all.text.indexOf("\"1kg\""))
        assertTrue(all.text.contains("1.25 \"bag\""))
        assertEquals(rows, (state.result as RestockObservation.Ready).needs)
    }

    @Test fun chineseSelectedAtThresholdNoUnitConversionAndExactLongCents() {
        val state = terminal(
            need(81, "牛奶", "无糖", "瓶", 205, 205),
            need(82, "测试", "", "自定义单位", 1, Long.MAX_VALUE)
        )
        val at = preview(state, RestockFilter.AT_THRESHOLD, Lang.ZH)
        assertEquals("补货核对清单（账面库存快照，不是采购建议或订单）\n" +
            "筛选：达到阈值；共 1 条记录\n\n" +
            "1. \"牛奶\" / \"无糖\"\n" +
            "达到阈值；账面库存：2.05 \"瓶\"；阈值：2.05 \"瓶\"；差额：0 \"瓶\"\n", at.text)
        assertTrue(at.disclosure.contains("可能保留或上传"))
        assertTrue(at.disclosure.contains("不会发送"))
        val below = preview(state, RestockFilter.BELOW)
        assertTrue(below.text.contains("0.01 \"自定义单位\""))
        assertTrue(below.text.contains("92233720368547758.07 \"自定义单位\""))
        assertTrue(below.text.contains("92233720368547758.06 \"自定义单位\""))
    }

    @Test fun controlUnicodeAndLiteralEscapesDoNotForgeRows() {
        val value = "A\\u000a\n\r\t\u0000\u0085\u2028\u2029\u202e\u2067\u206f\u061c\u200f\ufeff\"😀👩‍🍳中文"
        val text = preview(terminal(need(1, value, "x\ny", "件"))).text
        val escaped = "\"A\\\\u000a\\u000a\\u000d\\u0009\\u0000\\u0085\\u2028\\u2029\\u202e\\u2067\\u206f\\u061c\\u200f\\ufeff\\\"😀👩‍🍳中文\""
        assertTrue(text.contains(escaped))
        assertTrue(text.contains("\"x\\u000ay\""))
        assertFalse(text.contains('\r'))
        assertFalse(text.contains('\u202e'))
        assertFalse(text.contains('\u0085'))
        assertFalse(text.contains('\u206f'))
        assertEquals(1, text.lines().count { it.startsWith("1. ") })
        assertFalse(text.lines().any { it == "y\"" })
    }

    @Test fun invalidEmptyAndUnavailableFailWithoutPayload() {
        assertEquals(RestockShareUnavailable.NOT_READY, unavailable(RestockDialogState.Closed))
        assertEquals(RestockShareUnavailable.NOT_READY, unavailable(RestockDialogState.Loading(Any())))
        listOf(RestockObservation.TooManyConfigured, RestockObservation.TooMuchText,
            RestockObservation.Unsupported, RestockObservation.ReadFailed).forEach {
            assertEquals(RestockShareUnavailable.NOT_READY,
                unavailable(RestockDialogState.Terminal(Any(), it)))
        }
        assertEquals(RestockShareUnavailable.EMPTY, unavailable(terminal()))
        assertEquals(RestockShareUnavailable.EMPTY,
            unavailable(terminal(need(1, "Only below")), RestockFilter.DEPLETED))
        val valid = need(1, "Valid")
        for (bad in listOf(
            valid.copy(name = ""), valid.copy(unit = " "), valid.copy(name = "\ud800"),
            valid.copy(spec = "\udc00"), valid.copy(quantityCents = -1),
            valid.copy(differenceCents = 1), valid.copy(thresholdCents = 0),
            valid.copy(level = RestockLevel.DEPLETED),
            valid.copy(name = "中".repeat(1366))
        )) {
            assertEquals(RestockShareUnavailable.INVALID, unavailable(terminal(bad)))
            assertEquals(RestockShareUnavailable.INVALID,
                unavailable(terminal(bad), RestockFilter.AT_THRESHOLD))
        }
        assertEquals(RestockShareUnavailable.INVALID, unavailable(terminal(valid, valid)))
        assertEquals(RestockShareUnavailable.INVALID, unavailable(terminal(
            *(1L..501L).map { need(it, "X") }.toTypedArray())))
    }

    @Test fun byteAndUtf16LimitsNeverTruncate() {
        fun rows(name: String, count: Int) =
            terminal(*(1..count).map { need(it.toLong(), name) }.toTypedArray())
        val small = preview(rows("中".repeat(1000), 2))
        assertTrue(small.text.toByteArray(Charsets.UTF_8).size <= RESTOCK_SHARE_MAX_UTF8_BYTES)
        assertTrue(small.text.length * 2 <= RESTOCK_SHARE_MAX_UTF16_BYTES)
        // Chinese UTF-8 exceeds its bound while UTF-16 would still fit.
        assertEquals(RestockShareUnavailable.TOO_LARGE, unavailable(rows("中".repeat(1000), 11)))
        // ASCII hits UTF-16 bound well below UTF-8 bound.
        assertEquals(RestockShareUnavailable.TOO_LARGE, unavailable(rows("a".repeat(4096), 4)))
        // Escaped controls can expand manyfold; still no partial payload.
        assertEquals(RestockShareUnavailable.TOO_LARGE, unavailable(rows("a" + "\n".repeat(4095), 1)))
    }

    @Test fun exactByteBoundariesAndRawReaderAggregateBound() {
        fun ascii(last: String) = terminal(
            need(1, "a".repeat(4096)), need(2, "a".repeat(4096)),
            need(3, "a".repeat(4096)), need(4, last))
        val base = preview(ascii("x")).text
        val remaining = RESTOCK_SHARE_MAX_UTF16_BYTES / 2 - base.length
        assertTrue(remaining in 1..4094)
        val exact = "x" + "a".repeat(remaining)
        assertEquals(RESTOCK_SHARE_MAX_UTF16_BYTES, preview(ascii(exact)).text.length * 2)
        assertEquals(RestockShareUnavailable.TOO_LARGE, unavailable(ascii(exact + "a")))

        fun multibyte(last: String) = terminal(
            *((1L..10L).map { need(it, "中".repeat(1000)) } + need(11L, last)).toTypedArray())
        val b8 = preview(multibyte("x")).text.toByteArray(Charsets.UTF_8).size
        val r8 = RESTOCK_SHARE_MAX_UTF8_BYTES - b8
        assertTrue(r8 in 1..4094)
        val exact8 = "x" + "中".repeat(r8 / 3) + "a".repeat(r8 % 3)
        val result8 = preview(multibyte(exact8)).text
        assertEquals(RESTOCK_SHARE_MAX_UTF8_BYTES, result8.toByteArray(Charsets.UTF_8).size)
        assertTrue(result8.length * 2 < RESTOCK_SHARE_MAX_UTF16_BYTES)
        assertEquals(RestockShareUnavailable.TOO_LARGE, unavailable(multibyte(exact8 + "a")))

        val excessiveSource = terminal(*((1L..257L).map { need(it, "x".repeat(4096)) }).toTypedArray())
        assertEquals(RestockShareUnavailable.INVALID,
            unavailable(excessiveSource, RestockFilter.AT_THRESHOLD))
    }

    @Test fun previewBindsExactTerminalFilterLanguageAndEpochIncludingAba() {
        val owner = Any()
        val state = RestockDialogState.Terminal(owner, RestockObservation.Ready(listOf(need(6, "Item"))))
        val epoch = Any()
        val result = preview(state, RestockFilter.BELOW, Lang.EN, epoch)
        assertTrue(result.matches(state, RestockFilter.BELOW, Lang.EN, epoch))
        assertFalse(result.matches(state, RestockFilter.ALL, Lang.EN, epoch))
        assertFalse(result.matches(state, RestockFilter.BELOW, Lang.ZH, epoch))
        assertFalse(result.matches(state, RestockFilter.BELOW, Lang.EN, Any()))
        assertFalse(result.matches(RestockDialogState.Loading(owner), RestockFilter.BELOW, Lang.EN, epoch))
        assertFalse(result.matches(RestockDialogState.Terminal(owner, state.result), RestockFilter.BELOW, Lang.EN, epoch))
        assertFalse(result.matches(RestockDialogState.Closed, RestockFilter.BELOW, Lang.EN, epoch))
    }
}
