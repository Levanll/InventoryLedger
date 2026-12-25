package cn.levanll.inventory.ui

import cn.levanll.inventory.data.dao.ItemWithCategory
import cn.levanll.inventory.domain.HierarchyCategory
import cn.levanll.inventory.domain.HierarchyPathSegment
import cn.levanll.inventory.domain.ObservedHierarchyCategory
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HierarchyFilterOwnershipTest {
    private fun selection(id: Long = 7, name: String = "QA-Leaf", root: Long = 1): HierarchyFilterSelection =
        requireNotNull(HierarchyFilterSelection.from(HierarchyCategory(
            ObservedHierarchyCategory(id, root, 2, 100, name),
            listOf(HierarchyPathSegment(root, "QA-Root"), HierarchyPathSegment(id, name))
        )))

    private fun legacy() = InventoryUiState(
        keyword = "A", selectedCat = 7L, requestedWindowLimit = 300,
        visibleRowsScope = InventoryFilterScope("A", 7L, 300),
        loading = false, totalQty = 41.0, lowCount = 3, inStockKinds = 9,
        expiringCount = 2, usedUpExpanded = true, collapsedRoots = setOf(8L),
        expiredDialogShown = true, launchExpiryDecision = LaunchExpiryDecision.RESOLVED
    )

    private fun row(id: Long) = ItemWithCategory(
        id = id, name = "QA", spec = "", unit = "件", barcode = null, categoryId = 7L,
        quantity = 1.0, lowThreshold = 0.0, imageUri = null, note = null, createdAt = 0,
        updatedAt = 0, catL1 = null, catL2 = null, catL3 = null, catL1Id = null, catL2Id = null,
        expiryEnabled = false, productionDate = null, shelfLifeDays = null, expiryAt = null, daysLeft = null
    )

    private fun ready(s: HierarchyFilterSelection = selection(), limit: Int = 100): InventoryUiState =
        legacy().copy(selectedCat = null, hierarchySelection = s, requestedWindowLimit = limit,
            visibleRowsScope = InventoryFilterScope("A", null, limit, s),
            items = (1..limit).map { row(it.toLong()) }, hasMoreInStockMatches = true)

    @Test fun hierarchyAndLegacySameIdNeverOwnEachOthersVisibleRows() {
        val old = legacy()
        val selected = ready()
        assertTrue(old.ownsVisibleRows); assertTrue(selected.ownsVisibleRows)
        assertFalse(selected.copy(visibleRowsScope = old.visibleRowsScope).ownsVisibleRows)
        assertFalse(selected.copy(selectedCat = 7L).ownsVisibleRows)
        assertFalse(selected.copy(hierarchySelection = selection(name = "Renamed")).ownsVisibleRows)
        assertFalse(selected.copy(hierarchySelection = selection(root = 2)).ownsVisibleRows)
        assertEquals(selection(), selection())
        assertNotEquals(selection(), selection(name = "QA-Leaf "))
    }

    @Test fun legacyRootAllAndKeywordTransitionsRetainUnrelatedState() {
        val old = legacy()
        assertNull(changedInventoryFilter(old, "A", 7L))
        val hierarchy = requireNotNull(changedHierarchyFilter(old, selection()))
        assertNull(hierarchy.selectedCat)
        assertEquals(100, hierarchy.requestedWindowLimit)
        val root = requireNotNull(changedInventoryFilter(hierarchy, "A", 7L))
        val all = requireNotNull(changedInventoryFilter(hierarchy, "A", null))
        val typed = requireNotNull(changedInventoryKeyword(hierarchy, " A "))
        assertEquals(selection(), typed.hierarchySelection)
        assertEquals(" A ", typed.keyword)
        for (state in listOf(hierarchy, root, all, typed)) {
            assertEquals(100, state.requestedWindowLimit)
            assertFalse(state.ownsVisibleRows); assertTrue(state.loading)
            assertEquals(old.totalQty, state.totalQty, 0.0)
            assertEquals(old.lowCount, state.lowCount)
            assertEquals(old.expiringCount, state.expiringCount)
            assertEquals(old.inStockKinds, state.inStockKinds)
            assertEquals(old.usedUpExpanded, state.usedUpExpanded)
            assertEquals(old.collapsedRoots, state.collapsedRoots)
            assertEquals(old.launchExpiryDecision, state.launchExpiryDecision)
        }
        assertNull(root.hierarchySelection); assertNull(all.hierarchySelection)
        assertEquals(7L, root.selectedCat); assertNull(all.selectedCat)
        assertEquals(changedInventoryFilter(old, " B ", 7L), changedInventoryKeyword(old, " B "))
    }

    @Test fun passivePathRefusalCannotReadoptEvenOnKeywordOrGlobalFailure() {
        for (reason in HierarchyFilterFailure.entries.filter { it != HierarchyFilterFailure.READ_FAILED }) {
            assertLatchedRefusal(reason)
        }
        val old = ready()
        val gate = InventoryRefreshGate()
        val request = gate.begin("A", null, 100, old.hierarchySelection)
        val transient = hierarchyFailureState(old, request, HierarchyFilterFailure.READ_FAILED)
        assertTrue(hierarchyRowsAllowed(transient))
        val retry = intendedInventoryRefresh(transient)
        assertTrue(retry.loading)
        assertNull(retry.hierarchyFailure)
        assertFalse(retry.ownsVisibleRows)
    }

    private fun assertLatchedRefusal(reason: HierarchyFilterFailure) {
        val s = ready()
        val gate = InventoryRefreshGate()
        val r = gate.begin("A", null, 100, s.hierarchySelection)
        val refused = hierarchyFailureState(s, r, reason)
        assertFalse(refused.ownsVisibleRows); assertFalse(refused.hasMoreInStockMatches)
        assertTrue(refused.filterLoadFailed); assertFalse(refused.loading)
        assertFalse(hierarchyRowsAllowed(refused))
        assertSame(refused, intendedInventoryRefresh(refused))
        assertNull(nextInventoryWindowLimit(refused, refused))
        val typed = requireNotNull(changedInventoryKeyword(refused, "A "))
        assertFalse(hierarchyRowsAllowed(typed)); assertFalse(typed.loading)
        assertEquals(reason, typed.hierarchyFailure)
        var current = typed
        val passive = requireNotNull(admitInventoryRead(gate, typed, intendedInventoryRefresh(typed),
            { current }, { current = it }))
        assertFalse(passive.hierarchyRowsAllowed)
        val still = hierarchyFailureState(typed.copy(totalQty = 55.0), passive, HierarchyFilterFailure.READ_FAILED)
        assertEquals(reason, still.hierarchyFailure)
        assertEquals(55.0, still.totalQty, 0.0)
        val reselected = requireNotNull(changedHierarchyFilter(still, selection()))
        assertTrue(hierarchyRowsAllowed(reselected)); assertTrue(reselected.loading)
        assertNull(reselected.hierarchyFailure)
        assertNull(changedHierarchyFilter(s, selection()))
        val cleared = requireNotNull(changedInventoryFilter(refused, refused.keyword, null))
        assertNull(cleared.hierarchyFailure); assertNull(cleared.hierarchySelection)
        assertTrue(hierarchyRowsAllowed(cleared))
    }

    @Test fun sameScopeHierarchyRefreshInvalidatesRowsAndWindowWhileLegacyRetains() {
        val old = legacy()
        assertSame(old, intendedInventoryRefresh(old))
        val current = ready(limit = 300)
        val next = intendedInventoryRefresh(current)
        assertTrue(next.loading); assertFalse(next.ownsVisibleRows); assertFalse(next.hasMoreInStockMatches)
        assertEquals(300, next.requestedWindowLimit)
        assertEquals(current.hierarchySelection, next.hierarchySelection)
        assertEquals(current.items, next.items)
        assertNull(nextInventoryWindowLimit(current, next))
        val expanded = requireNotNull(expandedInventoryWindow(current, current))
        assertEquals(400, expanded.requestedWindowLimit)
        assertEquals(selection(), expanded.hierarchySelection)
        assertNull(nextInventoryWindowLimit(current, expanded))
    }

    @Test fun synchronousStateFlowReentryBToCDoesNotDispatchBOrReadLiveCOnItsBehalf() = runBlocking {
        val a = legacy()
        val b = requireNotNull(changedHierarchyFilter(a, selection()))
        val state = MutableStateFlow(a)
        val gate = InventoryRefreshGate()
        var cRequest: InventoryRefreshGate.Request? = null
        val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            state.collect { displayed ->
                if (displayed === b) {
                    val c = requireNotNull(changedInventoryFilter(displayed, "C", null))
                    cRequest = admitInventoryRead(gate, displayed, c, { state.value }, { state.value = it })
                }
            }
        }
        try {
            val bRequest = admitInventoryRead(gate, a, b, { state.value }, { state.value = it })
            assertNull(bRequest)
            assertEquals("C", state.value.keyword)
            val c = requireNotNull(cRequest)
            assertTrue(ownsInventoryRead(gate, c, state.value))
            assertNull(c.hierarchySelection)
        } finally { observer.cancelAndJoin() }
    }

    @Test fun synchronousStateFlowReentryBToCToBStillRejectsFirstToken() = runBlocking {
        val a = legacy()
        val b = requireNotNull(changedHierarchyFilter(a, selection()))
        val state = MutableStateFlow(a)
        val gate = InventoryRefreshGate()
        var firstC: InventoryRefreshGate.Request? = null
        var newerB: InventoryRefreshGate.Request? = null
        var handled = false
        val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            state.collect { displayed ->
                if (displayed === b && !handled) {
                    handled = true
                    val c = requireNotNull(changedInventoryFilter(displayed, "C", null))
                    firstC = admitInventoryRead(gate, displayed, c, { state.value }, { state.value = it })
                    newerB = admitInventoryRead(gate, c, b, { state.value }, { state.value = it })
                }
            }
        }
        try {
            val initialB = admitInventoryRead(gate, a, b, { state.value }, { state.value = it })
            assertNull(initialB)
            assertSame(b, state.value)
            assertFalse(gate.isCurrent(requireNotNull(firstC)))
            assertTrue(gate.isCurrent(requireNotNull(newerB)))
        } finally { observer.cancelAndJoin() }
    }

    @Test fun staleSameScopePublicationAndReentrantResultCannotReportCurrentSuccess() {
        val gate = InventoryRefreshGate()
        var state = ready()
        val first = gate.begin("A", null, 100, state.hierarchySelection)
        val second = gate.begin("A", null, 100, state.hierarchySelection)
        assertFalse(publishInventoryRead(gate, first, { state }, { state = it }) { it.copy(totalQty = 90.0) })
        assertEquals(41.0, state.totalQty, 0.0)
        val before = state
        val complete = publishInventoryRead(gate, second, { state }, { published ->
            state = published
            val changed = requireNotNull(changedInventoryFilter(published, "C", 7L))
            requireNotNull(admitInventoryRead(gate, published, changed, { state }, { state = it }))
        }) { it.copy(totalQty = 99.0) }
        assertFalse(complete)
        assertEquals("C", state.keyword)
        assertNull(state.hierarchySelection)
        assertFalse(publishInventoryRead(gate, second, { state }, { state = it }) { before })
    }

    @Test fun unrelatedLegacyStateFlowCopiesRetainAdmissionAndResultOwnership() =
        verifyUnrelatedCopies(explicit = false)

    @Test fun unrelatedHierarchyStateFlowCopiesRetainAdmissionAndResultOwnership() =
        verifyUnrelatedCopies(explicit = true)

    private fun verifyUnrelatedCopies(explicit: Boolean) = runBlocking {
        val a = legacy()
        val b = requireNotNull(if (explicit) changedHierarchyFilter(a, selection())
            else changedInventoryFilter(a, "B", null))
        val state = MutableStateFlow(a)
        val gate = InventoryRefreshGate()
        var copiedAdmission = false
        var copiedResult = false
        val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            state.collect { displayed ->
                if (displayed === b && !copiedAdmission) {
                    copiedAdmission = true
                    state.value = displayed.copy(collapsedRoots = setOf(99L), expiringCount = 8)
                } else if (!displayed.loading && displayed.ownsVisibleRows &&
                    displayed.items.singleOrNull()?.id == 123L && !copiedResult) {
                    copiedResult = true
                    state.value = displayed.copy(usedUpExpanded = false, lowCount = 0)
                }
            }
        }
        try {
            val request = requireNotNull(admitInventoryRead(gate, a, b, { state.value }, { state.value = it }))
            assertTrue(copiedAdmission)
            assertNotSame(b, state.value)
            assertTrue(state.value.loading)
            assertEquals(setOf(99L), state.value.collapsedRoots)
            assertEquals(8, state.value.expiringCount)
            assertTrue(publishInventoryRead(gate, request, { state.value }, { state.value = it }) {
                it.copy(items = listOf(row(123L)), usedUp = listOf(row(124L)),
                    visibleRowsScope = request.scope, loading = false, filterLoadFailed = false,
                    hierarchyFailure = null, lowCount = 11)
            })
            assertTrue(copiedResult)
            assertFalse(state.value.loading)
            assertTrue(state.value.ownsVisibleRows)
            assertEquals(setOf(99L), state.value.collapsedRoots)
            assertEquals(8, state.value.expiringCount)
            assertFalse(state.value.usedUpExpanded)
            assertEquals(0, state.value.lowCount)
            assertEquals(listOf(123L), state.value.items.map { it.id })
            assertEquals(listOf(124L), state.value.usedUp.map { it.id })
            assertTrue(ownsInventoryRead(gate, request, state.value))
        } finally { observer.cancelAndJoin() }
    }

    @Test fun changedRelevantRowOwnershipAfterPublicationIsNotReportedAsSuccess() {
        val gate = InventoryRefreshGate()
        val a = ready()
        var state = a
        val b = intendedInventoryRefresh(a)
        assertNull(admitInventoryRead(gate, a, b, { state }, {
            state = it.copy(visibleRowsScope = a.visibleRowsScope)
        }))
        state = b
        val request = requireNotNull(admitInventoryRead(gate, b, b, { state }, { state = it }))
        assertFalse(publishInventoryRead(gate, request, { state }, {
            state = it.copy(items = listOf(row(9L)))
        }) { it.copy(items = listOf(row(8L)), visibleRowsScope = request.scope, loading = false) })
        assertEquals(listOf(9L), state.items.map { it.id })
    }

    @Test fun contradictoryOrStaleAdmissionNeverReplacesLatestValidRequest() {
        val gate = InventoryRefreshGate()
        var current = ready()
        val valid = gate.begin("A", null, 100, current.hierarchySelection)
        assertNull(admitInventoryRead(gate, current.copy(), current, { current }, { current = it }))
        val contradictory = current.copy(selectedCat = 7L)
        assertNull(admitInventoryRead(gate, current, contradictory, { current }, { current = it }))
        assertTrue(gate.isCurrent(valid))
        assertTrue(ownsInventoryRead(gate, valid, current))
    }
}
