package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.JournalNumber
import cn.levanll.inventory.domain.JournalKind
import cn.levanll.inventory.domain.JournalReason
import cn.levanll.inventory.domain.JournalRow
import cn.levanll.inventory.domain.JournalWindow
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale
import java.util.SimpleTimeZone
import java.util.TimeZone

class ItemJournalPresentationTest {
    @Test fun exactIntegerAndRoundTripRealNeverRoundOrAttachUnits() {
        assertEquals("9223372036854775807", formatJournalNumber(JournalNumber.Integer(Long.MAX_VALUE)))
        assertEquals("-9223372036854775808", formatJournalNumber(JournalNumber.Integer(Long.MIN_VALUE)))
        assertEquals("9007199254740993", formatJournalNumber(JournalNumber.Integer(9007199254740993L)))
        assertEquals("-0.0", formatJournalNumber(JournalNumber.Real((-0.0).toRawBits())))
        for (value in listOf(0.125, -1.125, Double.MIN_VALUE, Double.MAX_VALUE)) {
            val text = formatJournalNumber(JournalNumber.Real(value.toRawBits()))
            assertEquals(value.toRawBits(), text.toDouble().toRawBits())
        }
    }

    @Test fun recordedLocalTimeHasMillisOffsetAndLocaleNeutralFormat() {
        val zone = TimeZone.getTimeZone("GMT+08:00")
        assertEquals(JournalTimeText.Local("1970-01-01 08:00:00.123 +0800"), formatJournalTime(123L, zone))
        assertEquals(JournalTimeText.Local("1970-01-01 00:00:00.123 +0000"),
            formatJournalTime(123L, TimeZone.getTimeZone("UTC")))
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar"))
            assertEquals(JournalTimeText.Local("1970-01-01 08:00:00.123 +0800"), formatJournalTime(123L, zone))
            assertEquals("-0.125", formatJournalNumber(JournalNumber.Real((-0.125).toRawBits())))
        } finally { Locale.setDefault(previous) }
    }

    @Test fun subMinuteZoneOffsetsKeepRawEpochInsteadOfTruncatedOffset() {
        val epoch = 1764979200123L
        for (offset in listOf(30_000, -30_000, 3_630_000)) {
            val zone = SimpleTimeZone(offset, "SyntheticSubMinute")
            assertEquals(offset, zone.getOffset(epoch))
            assertEquals(JournalTimeText.RawEpochMillis(epoch.toString()), formatJournalTime(epoch, zone))
        }
    }

    @Test fun extremeOrOutOfRangeLocalYearUsesExactRawTimestampWithoutInventingDate() {
        val zone = TimeZone.getTimeZone("GMT-08:00")
        for (raw in listOf(Long.MIN_VALUE, -1L, 0L, Long.MAX_VALUE)) {
            assertEquals(JournalTimeText.RawEpochMillis(raw.toString()), formatJournalTime(raw, zone))
        }
        val end = 253402300799999L
        assertEquals(JournalTimeText.RawEpochMillis(end.toString()),
            formatJournalTime(end, TimeZone.getTimeZone("GMT+08:00")))
    }

    private fun record(id: Long, kind: JournalKind, reason: JournalReason = JournalReason.NONE,
                       ref: Long? = null) = JournalRow(
        id = id, itemId = 7, createdAt = id, kind = kind, reason = reason,
        delta = JournalNumber.Real((-0.0).toRawBits()),
        before = JournalNumber.Integer(Long.MAX_VALUE), after = JournalNumber.Integer(Long.MIN_VALUE),
        recordedReversalReferenceId = ref
    )

    @Test fun movementFilterUsesRecordedKindNotReasonOrDeltaAndPreservesOrder() {
        val rows = listOf(
            record(5, JournalKind.ADJUST, JournalReason.COUNT),
            record(4, JournalKind.OUT, JournalReason.REVERT, 3),
            record(3, JournalKind.IN, JournalReason.MANUAL),
            record(2, JournalKind.UNKNOWN, JournalReason.UNKNOWN),
            record(1, JournalKind.ADJUST, JournalReason.REVERT, 9)
        )
        val window = JournalWindow(rows, false)
        val all = filterJournalWindow(window, JournalMovementFilter.ALL)
        assertSame(rows, all.rows)
        assertEquals(5, all.loadedCount)
        val expected = mapOf(
            JournalMovementFilter.INBOUND to listOf(rows[2]),
            JournalMovementFilter.OUTBOUND to listOf(rows[1]),
            JournalMovementFilter.ADJUSTMENT to listOf(rows[0], rows[4]),
            JournalMovementFilter.UNKNOWN to listOf(rows[3])
        )
        expected.forEach { (filter, wanted) ->
            val actual = filterJournalWindow(window, filter)
            assertEquals(5, actual.loadedCount)
            assertEquals(wanted, actual.rows)
            actual.rows.zip(wanted).forEach { (got, original) -> assertSame(original, got) }
        }
        assertEquals(listOf(5L, 4L, 3L, 2L, 1L), window.rows.map { it.id })
    }

    @Test fun filteredEmptyAndNoLoadedRowsHaveDifferentLoadedDenominators() {
        val nonempty = JournalWindow(listOf(record(1, JournalKind.IN)), false)
        val noMatch = filterJournalWindow(nonempty, JournalMovementFilter.OUTBOUND)
        assertTrue(noMatch.rows.isEmpty())
        assertEquals(1, noMatch.loadedCount)
        val empty = JournalWindow(emptyList(), false)
        JournalMovementFilter.entries.forEach { filter ->
            val result = filterJournalWindow(empty, filter)
            assertTrue(result.rows.isEmpty())
            assertEquals(0, result.loadedCount)
        }
    }

    @Test fun fullLoadedWindowDenominatorDoesNotEstimateOlderHistory() {
        val rows = (50L downTo 1L).map { id ->
            record(id, if (id == 1L) JournalKind.ADJUST else JournalKind.OUT)
        }
        val window = JournalWindow(rows, true)
        val adjustment = filterJournalWindow(window, JournalMovementFilter.ADJUSTMENT)
        assertEquals(50, adjustment.loadedCount)
        assertEquals(1, adjustment.rows.size)
        assertSame(rows.last(), adjustment.rows.single())
        val unknown = filterJournalWindow(window, JournalMovementFilter.UNKNOWN)
        assertEquals(50, unknown.loadedCount)
        assertTrue(unknown.rows.isEmpty())
        assertTrue(window.hasOlderMatchingRecordObserved)
        assertSame(rows, window.rows)
        assertEquals(JournalMovementFilter.ALL, JournalMovementFilter.entries.first())
    }

    @Test fun staleProductFilterCallbackMutatesOnlyItsOriginalSelectionOwner() {
        val old = JournalFilterSelectionOwner()
        old.onClick(JournalMovementFilter.INBOUND)()
        assertEquals(JournalMovementFilter.INBOUND, old.value)
        val staleClick = old.onClick(JournalMovementFilter.OUTBOUND)

        // The dialog remembers a separate owner for each new presentation.
        val renewed = JournalFilterSelectionOwner()
        assertEquals(JournalMovementFilter.ALL, renewed.value)
        staleClick()
        assertEquals(JournalMovementFilter.OUTBOUND, old.value)
        assertEquals(JournalMovementFilter.ALL, renewed.value)

        renewed.onClick(JournalMovementFilter.ADJUSTMENT)()
        assertEquals(JournalMovementFilter.ADJUSTMENT, renewed.value)
        assertEquals(JournalMovementFilter.OUTBOUND, old.value)
    }
}
