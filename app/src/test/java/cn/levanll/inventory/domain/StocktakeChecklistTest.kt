package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class StocktakeChecklistTest {
    private val parentA = HierarchyPathSegment(1L, "服装")
    private val parentB = HierarchyPathSegment(2L, "家居")
    private val a = StocktakeCategory(3L, listOf(parentA, HierarchyPathSegment(3L, "配饰")))
    private val b = StocktakeCategory(4L, listOf(parentB, HierarchyPathSegment(4L, "配饰")))
    private val none = StocktakeCategory(null, emptyList())

    private fun row(id: Long, category: StocktakeCategory = a, quantity: Long = 100L,
                    unit: String = "件", revision: Long? = 10L) =
        StocktakeRow(id, category, "Same", "", unit, quantity, 1000L, 2000L, revision)
    private fun snapshot(vararg rows: StocktakeRow) =
        requireNotNull(StocktakeSnapshot.fromOrderedRows(rows.toList()))
    private fun load(session: StocktakeSession, value: StocktakeSnapshot): StocktakeState.Ready {
        val request = requireNotNull(session.begin(session.state))
        assertTrue(session.finish(request, StocktakeObservation.Ready(value)))
        return session.state as StocktakeState.Ready
    }

    @Test fun separateDuplicateNamesCategoriesAndUnitsIncludingKeptZero() {
        val s = StocktakeSession()
        val ready = load(s, snapshot(row(1L), row(2L, a, 0L), row(3L, b, 250L, "克"), row(4L, none)))
        assertEquals(listOf(a, b, none), ready.snapshot.categories)
        assertEquals(listOf(1L, 2L, 3L, 4L), ready.visibleRows.map { it.id })
        assertEquals(listOf(100L, 0L, 250L, 100L), ready.visibleRows.map { it.quantityCents })
        assertTrue(s.select(ready, StocktakeSelection.Exact(a)))
        val scoped = s.state as StocktakeState.Ready
        assertEquals(listOf(1L, 2L), scoped.visibleRows.map { it.id })
        assertFalse(s.mark(scoped, ready.snapshot.rows[2], true))
        assertTrue(s.mark(scoped, scoped.visibleRows[1], true))
        val marked = s.state as StocktakeState.Ready
        assertEquals(setOf(2L), marked.reviewed)
        assertEquals(1, marked.reviewedVisibleCount)
        assertTrue(s.select(marked, StocktakeSelection.Exact(b)))
        val other = s.state as StocktakeState.Ready
        assertEquals(listOf(3L), other.visibleRows.map { it.id })
        assertEquals(0, other.reviewedVisibleCount)
        assertTrue(s.select(other, StocktakeSelection.Exact(none)))
        assertEquals(listOf(4L), (s.state as StocktakeState.Ready).visibleRows.map { it.id })
    }

    @Test fun exactRenderedStateAndRowRejectCopiedStaleToggleAndEqualRefreshAba() {
        val s = StocktakeSession()
        val first = load(s, snapshot(row(1L)))
        val actual = first.visibleRows.single()
        assertFalse(s.mark(first, actual.copy(), true))
        assertTrue(s.mark(first, actual, true))
        val checked = s.state as StocktakeState.Ready
        assertFalse(s.mark(first, actual, false))
        assertTrue(s.select(checked, StocktakeSelection.All))
        val sameSelection = s.state as StocktakeState.Ready
        assertFalse(s.mark(checked, actual, false))
        val loading = requireNotNull(s.begin(sameSelection))
        assertFalse(s.mark(sameSelection, actual, false))
        assertNull(s.begin(sameSelection))
        assertTrue(s.finish(loading, StocktakeObservation.Ready(snapshot(row(1L)))))
        val refreshed = s.state as StocktakeState.Ready
        assertEquals(setOf(1L), refreshed.reviewed)
        assertNotSame(actual, refreshed.visibleRows.single())
        assertFalse(s.mark(refreshed, actual, false))
        assertFalse(s.finish(loading, StocktakeObservation.Ready(snapshot())))
        assertTrue(s.mark(refreshed, refreshed.visibleRows.single(), false))
        assertTrue((s.state as StocktakeState.Ready).reviewed.isEmpty())
    }

    @Test fun refreshDropsChangedRemovedAndQuantityAbaHistoryRevisionButKeepsExactPeer() {
        val s = StocktakeSession()
        var ready = load(s, snapshot(row(1L), row(2L), row(3L), row(4L), row(5L)))
        for (id in 1L..5L) {
            assertTrue(s.mark(ready, ready.visibleRows.single { it.id == id }, true))
            ready = s.state as StocktakeState.Ready
        }
        // id2 same quantity + timestamp, new ledger revision (ordinary ABA);
        // id3 removed; id4 renamed/moved; id6 newly retained/zero.
        val updated = load(s, snapshot(row(1L), row(2L, revision = 11L),
            row(4L, b).copy(name = "Changed"), row(5L).copy(updatedAt = 2001L),
            row(6L, none, 0L)))
        assertEquals(setOf(1L), updated.reviewed)
        assertEquals(listOf(1L, 2L, 4L, 5L, 6L), updated.visibleRows.map { it.id })
        assertFalse(s.mark(ready, ready.visibleRows.first(), false))
        val scoped = StocktakeSelection.Exact(b)
        assertTrue(s.select(updated, scoped))
        val renamed = StocktakeCategory(4L, listOf(parentB, HierarchyPathSegment(4L, "Renamed")))
        val new = load(s, snapshot(row(4L, renamed)))
        assertSame(StocktakeSelection.All, new.selection) // old exact path no longer exists
        assertTrue(new.reviewed.isEmpty())
    }

    @Test fun failedReadAndResetDoNotRetainReviewOrAcceptLateResult() {
        val s = StocktakeSession()
        val first = load(s, snapshot(row(1L)))
        assertTrue(s.mark(first, first.visibleRows.single(), true))
        val old = s.state
        val request = requireNotNull(s.begin(old))
        assertTrue(s.finish(request, StocktakeObservation.TooMany))
        assertTrue(s.state is StocktakeState.Unavailable)
        val retry = requireNotNull(s.begin(s.state))
        s.reset()
        assertFalse(s.finish(retry, StocktakeObservation.Ready(snapshot(row(1L)))))
        assertTrue(s.state is StocktakeState.Idle)
        assertTrue(load(s, snapshot(row(1L))).reviewed.isEmpty())
    }

    @Test fun boundedAndUnambiguousSnapshotsAndExactDecimalFormatting() {
        assertNull(StocktakeSnapshot.fromOrderedRows(List(STOCKTAKE_LIMIT + 1) { row(it + 1L) }))
        assertNotNull(StocktakeSnapshot.fromOrderedRows(List(STOCKTAKE_LIMIT) { row(it + 1L) }))
        assertNull(StocktakeSnapshot.fromOrderedRows(listOf(row(1L), row(1L))))
        assertNull(StocktakeSnapshot.fromOrderedRows(listOf(row(1L, quantity = -1L))))
        val contradictory = a.copy(path = listOf(parentA, HierarchyPathSegment(3L, "Other")))
        assertNull(StocktakeSnapshot.fromOrderedRows(listOf(row(1L), row(2L, contradictory))))
        assertEquals(listOf("0", "0.01", "0.1", "1", "2.05", "2.5", "92233720368547758.07"),
            listOf(0L, 1L, 10L, 100L, 205L, 250L, Long.MAX_VALUE).map(::stocktakeQuantity))
    }

    @Test fun publishedRowsPathAndIdsAreDetachedFromSuppliedContainers() {
        val rawPath = mutableListOf(parentA, HierarchyPathSegment(3L, "配饰"))
        val rawRows = mutableListOf(row(1L, StocktakeCategory(3L, rawPath)))
        val snap = requireNotNull(StocktakeSnapshot.fromOrderedRows(rawRows))
        rawRows.clear()
        rawPath.clear()
        assertEquals(listOf(1L), snap.rows.map { it.id })
        assertEquals(a.path, snap.rows.single().category.path)
        val s = StocktakeSession()
        val displayed = load(s, snap)
        assertTrue(s.mark(displayed, snap.rows.single(), true))
        assertEquals(setOf(1L), (s.state as StocktakeState.Ready).reviewed)
        assertTrue(displayed.reviewed.isEmpty())
    }
}
