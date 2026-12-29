package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class ItemJournalModelsTest {
    private val selected = 17L
    private fun row(id: Long, createdAt: Long = id, itemId: Long = selected): JournalRow =
        JournalRow(id, itemId, createdAt, JournalKind.IN, JournalReason.NONE,
            JournalNumber.Integer(1), JournalNumber.Integer(0), JournalNumber.Integer(1), null)

    private fun descending(size: Int): List<JournalRow> = (size downTo 1).map { row(it.toLong()) }

    @Test fun finiteRealBitsAndIntegerValuesArePreservedWithoutConversion() {
        for (value in listOf(0.0, -0.0, -1.125, 0.1, Double.MIN_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE)) {
            val observed = requireNotNull(journalReal(value))
            assertEquals(value.toRawBits(), observed.bits)
            assertEquals(value.toRawBits(), Double.fromBits(observed.bits).toRawBits())
        }
        assertNotEquals(journalReal(0.0), journalReal(-0.0))
        assertEquals(Long.MAX_VALUE, JournalNumber.Integer(Long.MAX_VALUE).value)
        assertEquals(Long.MIN_VALUE, JournalNumber.Integer(Long.MIN_VALUE).value)
        val integer: JournalNumber = JournalNumber.Integer(9007199254740993L)
        val real: JournalNumber = requireNotNull(journalReal(9007199254740993L.toDouble()))
        assertNotEquals(integer, real)
        for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertNull(journalReal(value))
            try {
                JournalNumber.Real(value.toRawBits())
                fail("nonfinite REAL model")
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun exactKindAndReasonTokensStayIndependentAndUnknownTokensAreNotExposed() {
        assertEquals(JournalKind.IN, journalKind("IN"))
        assertEquals(JournalKind.OUT, journalKind("OUT"))
        assertEquals(JournalKind.ADJUST, journalKind("ADJUST"))
        for (token in listOf("", "in", " IN", "IN ", "REVERT", "COUNT", "unknown")) {
            assertEquals(JournalKind.UNKNOWN, journalKind(token))
        }
        assertEquals(JournalReason.NONE, journalReason(null))
        assertEquals(JournalReason.MANUAL, journalReason("MANUAL"))
        assertEquals(JournalReason.COUNT, journalReason("COUNT"))
        assertEquals(JournalReason.REVERT, journalReason("REVERT"))
        for (token in listOf("", "count", "COUNT ", "IN", "some arbitrary reason")) {
            assertEquals(JournalReason.UNKNOWN, journalReason(token))
        }
        val unusual = row(1).copy(kind = journalKind("IN"), reason = journalReason("REVERT"),
            delta = JournalNumber.Integer(-7), before = JournalNumber.Integer(-3),
            after = requireNotNull(journalReal(0.125)), recordedReversalReferenceId = 1)
        val actual = requireNotNull(journalWindow(selected, listOf(unusual))).rows.single()
        assertEquals(unusual, actual) // No sign, pairing or arithmetic inference.
    }

    @Test fun strictUtf8UsesByteBoundRejectsMalformedAndPreservesValidText() {
        val text = " A汉𠮷 "
        val bytes = text.toByteArray(Charsets.UTF_8)
        assertEquals(text, journalDecodedText(bytes, bytes.size))
        assertNull(journalDecodedText(bytes, bytes.size - 1))
        assertEquals("", journalDecodedText(byteArrayOf(), 0))
        assertNull(journalDecodedText(byteArrayOf(), -1))
        assertNull(journalDecodedText(byteArrayOf(0x80.toByte()), 1))
        assertNull(journalDecodedText(byteArrayOf(0xc0.toByte(), 0x80.toByte()), 2))
        assertNull(journalDecodedText(byteArrayOf(0xe4.toByte(), 0xb8.toByte()), 2))
        assertNull(journalDecodedText(byteArrayOf(65, 0, 66), 3))
        assertEquals("A".repeat(ITEM_JOURNAL_IDENTITY_BYTES),
            journalDecodedText(ByteArray(ITEM_JOURNAL_IDENTITY_BYTES) { 65 }, ITEM_JOURNAL_IDENTITY_BYTES))
        assertNull(journalDecodedText(ByteArray(ITEM_JOURNAL_IDENTITY_BYTES + 1) { 65 }, ITEM_JOURNAL_IDENTITY_BYTES))
    }

    @Test fun zeroFiftyFiftyOneAndExcessRequireActualLookahead() {
        val empty = requireNotNull(journalWindow(selected, emptyList()))
        assertTrue(empty.rows.isEmpty())
        assertFalse(empty.hasOlderMatchingRecordObserved)
        for (size in listOf(1, 49, 50)) {
            val rows = descending(size)
            val result = requireNotNull(journalWindow(selected, rows))
            assertEquals(rows, result.rows)
            assertFalse(result.hasOlderMatchingRecordObserved)
        }
        val rows = descending(51)
        val result = requireNotNull(journalWindow(selected, rows))
        assertEquals(rows.take(50), result.rows)
        assertTrue(result.hasOlderMatchingRecordObserved)
        assertFalse(result.rows.any { it.id == rows.last().id })
        assertNull(journalWindow(selected, descending(52)))
    }

    @Test fun allRowsIncludingSentinelMustOwnExactItemAndHaveUniquePositiveIdsAndReferences() {
        val good = descending(51)
        assertNull(journalWindow(0, emptyList()))
        assertNull(journalWindow(-1, listOf(row(1))))
        assertNull(journalWindow(selected, good.dropLast(1) + good.last().copy(itemId = selected + 1)))
        assertNull(journalWindow(selected, good.dropLast(1) + good.last().copy(id = 0)))
        assertNull(journalWindow(selected, good.dropLast(1) + good.last().copy(id = -1)))
        assertNull(journalWindow(selected, good.dropLast(1) + good.last().copy(id = good.first().id)))
        assertNull(journalWindow(selected, good.dropLast(1) + good.last().copy(recordedReversalReferenceId = 0)))
        val neutral = good.dropLast(1) + good.last().copy(recordedReversalReferenceId = Long.MAX_VALUE)
        assertTrue(requireNotNull(journalWindow(selected, neutral)).hasOlderMatchingRecordObserved)
    }

    @Test fun strictTimestampThenIdDescendingUsesComparisonsNotOverflowOrReordering() {
        val rows = listOf(row(Long.MAX_VALUE, Long.MAX_VALUE), row(7, Long.MAX_VALUE),
            row(3, 0L), row(9, Long.MIN_VALUE), row(1, Long.MIN_VALUE))
        assertEquals(rows, requireNotNull(journalWindow(selected, rows)).rows)
        assertNull(journalWindow(selected, listOf(rows[1], rows[0])))
        assertNull(journalWindow(selected, listOf(rows[3], rows[2])))
        assertNull(journalWindow(selected, listOf(rows[4], rows[3])))
        assertNull(journalWindow(selected, listOf(row(1, 2), row(1, 1))))
    }

    @Test fun returnedPrefixIsAnIndependentReadOnlyCopyAndFlagsDoNotClaimCompleteness() {
        val source = descending(51).toMutableList()
        val result = requireNotNull(journalWindow(selected, source))
        val expected = source.take(50)
        source.clear()
        assertEquals(expected, result.rows)
        assertTrue(result.hasOlderMatchingRecordObserved)
        try {
            (result.rows as MutableList<JournalRow>).clear()
            fail("returned list was mutable")
        } catch (_: UnsupportedOperationException) { }
        assertEquals(expected, result.rows)
    }
    @Test fun recordedBarcodePreservesPrintableAsciiIncludingLeadingZerosAndSymbols() {
        for (value in listOf("00012345", "aA!%_-:/+?=", "x".repeat(ITEM_JOURNAL_BARCODE_BYTES))) {
            val observed = journalBarcodeObservation(true, value.encodeToByteArray()) as JournalBarcode.Displayable
            assertEquals(value, observed.value)
            assertEquals("JournalBarcode.Displayable", observed.toString())
        }
        assertNotEquals(journalBarcodeObservation(true, "abc".encodeToByteArray()),
            journalBarcodeObservation(true, "ABC".encodeToByteArray()))
    }

    @Test fun recordedBarcodeSeparatesMissingFromUnavailableAndNeverTruncatesOrNormalizes() {
        assertSame(JournalBarcode.NotRecorded, journalBarcodeObservation(false, null))
        assertSame(JournalBarcode.Unavailable, journalBarcodeObservation(false, byteArrayOf(65)))
        assertSame(JournalBarcode.Unavailable, journalBarcodeObservation(true, null))
        for (raw in listOf(byteArrayOf(), byteArrayOf(0), byteArrayOf(0x80.toByte()),
            " ".encodeToByteArray(), " a".encodeToByteArray(), "a ".encodeToByteArray(),
            "a b".encodeToByteArray(), "a\n".encodeToByteArray(), "a\u007f".encodeToByteArray(),
            "商品".encodeToByteArray(), "a\u202eb".encodeToByteArray(),
            "x".repeat(ITEM_JOURNAL_BARCODE_BYTES + 1).encodeToByteArray())) {
            assertSame(JournalBarcode.Unavailable, journalBarcodeObservation(true, raw))
        }
    }

}
