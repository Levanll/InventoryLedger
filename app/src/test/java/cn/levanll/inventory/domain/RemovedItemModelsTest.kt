package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class RemovedItemModelsTest {
    private fun raw(id: Long, time: Long = id, name: String = "same", spec: String = "spec") =
        ObservedRemovedItem(id, name.toByteArray(Charsets.UTF_8), spec.toByteArray(Charsets.UTF_8), time)

    private fun ordered(size: Int) = (size downTo 1).map { raw(it.toLong()) }

    @Test fun zeroOneFiftyAndFiftyOneHaveExactObservedPrefixAndLookahead() {
        val empty = requireNotNull(removedItemWindow(emptyList()))
        assertTrue(empty.rows.isEmpty())
        assertFalse(empty.hasMoreMatchingRowsObserved)
        for (size in listOf(1, 50, 51)) {
            val window = requireNotNull(removedItemWindow(ordered(size)))
            assertEquals(ordered(size).take(50).map { it.id }, window.rows.map { it.id })
            assertEquals(size == 51, window.hasMoreMatchingRowsObserved)
        }
        assertNull(removedItemWindow(ordered(52)))
    }

    @Test fun signedTimestampExtremesAndExactIdTieNeverSubtractOrNegate() {
        val rows = listOf(
            raw(Long.MAX_VALUE, Long.MAX_VALUE),
            raw(2, Long.MAX_VALUE),
            raw(8, 0),
            raw(7, -1),
            raw(5, Long.MIN_VALUE)
        )
        val window = requireNotNull(removedItemWindow(rows))
        assertEquals(rows.map { it.id }, window.rows.map { it.id })
        assertEquals(rows.map { it.deletedAtMillis }, window.rows.map { it.deletedAtMillis })
        assertFalse(window.hasMoreMatchingRowsObserved)
        assertNull(removedItemWindow(listOf(rows.last(), rows.first())))
        assertNull(removedItemWindow(listOf(rows[1], rows[0])))
    }

    @Test fun invalidIdsAndDuplicateIdentityRejectAllEvenWithDifferentTime() {
        assertNull(removedItemWindow(listOf(raw(0))))
        assertNull(removedItemWindow(listOf(raw(-1))))
        assertNull(removedItemWindow(listOf(raw(Long.MIN_VALUE))))
        assertNull(removedItemWindow(listOf(raw(3, 4), raw(3, 3))))
        assertNull(removedItemWindow(listOf(raw(3, 4), raw(3, 4))))
    }

    @Test fun identicalNamesAndSpecsKeepDistinctRawIdsAndTimes() {
        val window = requireNotNull(removedItemWindow(listOf(raw(10, 4), raw(9, 4), raw(3, -1))))
        assertEquals(listOf(10L, 9L, 3L), window.rows.map { it.id })
        assertEquals(listOf(4L, 4L, -1L), window.rows.map { it.deletedAtMillis })
        assertTrue(window.rows.all { it.name == "same" && it.spec == "spec" })
    }

    @Test fun utf8ExactBoundEmptyWhitespaceControlsAndSupplementaryScalarsPreserved() {
        val exact = "😀".repeat(1024)
        assertEquals(4096, exact.toByteArray(Charsets.UTF_8).size)
        assertEquals(exact, removedItemDecodedText(exact.toByteArray(Charsets.UTF_8)))
        assertNull(removedItemDecodedText((exact + "a").toByteArray(Charsets.UTF_8)))
        val exactRaw = "  \r\n\u0000e\u0301😀 "
        val window = requireNotNull(removedItemWindow(listOf(raw(1, name = exactRaw, spec = ""))))
        assertEquals(exactRaw, window.rows.single().name)
        assertEquals("", window.rows.single().spec)
        assertEquals("", removedItemDecodedText(byteArrayOf()))
    }

    @Test fun malformedUtf8RejectsFieldAndEntireObservedPrefix() {
        val invalid = listOf(
            byteArrayOf(0x80.toByte()),
            byteArrayOf(0xc0.toByte(), 0x80.toByte()),
            byteArrayOf(0xf0.toByte(), 0x9f.toByte()),
            byteArrayOf(0xed.toByte(), 0xa0.toByte(), 0x80.toByte())
        )
        for (bytes in invalid) {
            assertNull(removedItemDecodedText(bytes))
            assertNull(removedItemWindow(listOf(raw(2), raw(1).copy(nameUtf8 = bytes))))
            assertNull(removedItemWindow(listOf(raw(2), raw(1).copy(specUtf8 = bytes))))
        }
    }

    @Test fun invalidLookaheadRejectsAllAndExactAggregateBoundIsAccepted() {
        val good = ordered(51)
        val oversized = ByteArray(4097) { 65 }
        val malformed = byteArrayOf(0xff.toByte())
        assertNull(removedItemWindow(good.dropLast(1) + good.last().copy(specUtf8 = oversized)))
        assertNull(removedItemWindow(good.dropLast(1) + good.last().copy(nameUtf8 = malformed)))
        assertNull(removedItemWindow(good.dropLast(1) + good.last().copy(id = 2)))
        assertNull(removedItemWindow(good.dropLast(1) + good.last().copy(deletedAtMillis = 100)))
        val exact = "a".repeat(4096)
        val max = good.map { raw(it.id, it.deletedAtMillis, exact, exact) }
        val sum = max.sumOf { it.nameUtf8.size + it.specUtf8.size }
        assertEquals(REMOVED_ITEM_TOTAL_TEXT_BYTES, sum)
        assertTrue(requireNotNull(removedItemWindow(max)).hasMoreMatchingRowsObserved)
    }

    @Test fun returnedWindowIsDetachedImmutableAndDoesNotExposeRawBuffers() {
        val input = arrayListOf(raw(2), raw(1))
        val snapshot = requireNotNull(removedItemWindow(input))
        input[0].nameUtf8.fill(0)
        input[0].specUtf8.fill(0)
        input.clear()
        assertEquals(listOf(2L, 1L), snapshot.rows.map { it.id })
        assertEquals("same", snapshot.rows.first().name)
        assertEquals("spec", snapshot.rows.first().spec)
        try {
            (snapshot.rows as MutableList<RemovedItemRow>).clear()
            fail("expected immutable detached rows")
        } catch (_: UnsupportedOperationException) {
            assertEquals(2, snapshot.rows.size)
        }
    }
}
