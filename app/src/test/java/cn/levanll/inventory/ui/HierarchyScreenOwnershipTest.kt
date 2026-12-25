package cn.levanll.inventory.ui

import cn.levanll.inventory.data.dao.CategoryStat
import cn.levanll.inventory.data.dao.ItemWithCategory
import cn.levanll.inventory.domain.CategoryHierarchy
import cn.levanll.inventory.domain.CategoryHierarchyObservation
import cn.levanll.inventory.domain.ObservedHierarchyCategory
import org.junit.Assert.*
import org.junit.Test

class HierarchyScreenOwnershipTest {
    private val epoch = Any()
    private fun selection(): HierarchyFilterSelection {
        val graph = CategoryHierarchy.fromObserved(listOf(
            ObservedHierarchyCategory(1L, null, 1, 1, "QA/Root"),
            ObservedHierarchyCategory(2L, 1L, 2, 1, "QA Leaf")
        )) as CategoryHierarchyObservation.Ready
        return requireNotNull(HierarchyFilterSelection.from(graph.hierarchy.rows.last()))
    }
    private fun row(id: Long, qty: Double = 1.0, sub: Long = 2L) = ItemWithCategory(
        id = id, name = "QA", spec = "", unit = "件", barcode = null, categoryId = sub,
        quantity = qty, lowThreshold = 0.0, imageUri = null, note = null, createdAt = 0,
        updatedAt = 0, catL1 = "QA/Root", catL2 = "QA Leaf", catL3 = null,
        catL1Id = 1L, catL2Id = sub, expiryEnabled = false, productionDate = null,
        shelfLifeDays = null, expiryAt = null, daysLeft = null
    )
    private fun legacy() = InventoryUiState(
        items = listOf(row(1L), row(2L)), usedUp = listOf(row(3L, 0.0)),
        loading = false, usedUpExpanded = true, visibleRowsScope = InventoryFilterScope("", null)
    )
    private fun explicit(): InventoryUiState {
        val choice = selection()
        return legacy().copy(hierarchySelection = choice, visibleRowsScope = InventoryFilterScope("", null, hierarchySelection = choice))
    }
    private fun entry(state: InventoryUiState, token: Any? = epoch) = HierarchyScreenEntry(state, token)
    private fun live(state: InventoryUiState, token: Any? = epoch, tab: Boolean = true,
        inbound: Boolean = false, resumed: Boolean = true, priority: Boolean = true) =
        HierarchyScreenLive(state, token, tab, inbound, resumed, priority)

    @Test fun legacyToLegacyRetainsExistingActionAdmissionRules() {
        val a = legacy()
        val b = a.copy(keyword = "different", loading = true)
        val old = entry(a, null)
        val closedScreen = live(b, null, tab = false, inbound = true, resumed = false, priority = false)
        for (action in HierarchyScreenAction.entries) assertTrue(hierarchyScreenAllows(old, closedScreen, action))
        assertTrue(hierarchyScreenAllowsRow(old, null, closedScreen))
        assertTrue(hierarchyScreenAllowsGroup(old, null, closedScreen))
        assertTrue(hierarchyScreenAllowsUsedUpHeader(old, closedScreen))
    }

    @Test fun globalActionsAreIndependentOfQuerySnapshotButOwnExplicitContext() {
        val a = explicit()
        val old = entry(a)
        val b = a.copy(keyword = "B", loading = true, visibleRowsScope = null)
        assertTrue(hierarchyScreenAllows(old, live(b), HierarchyScreenAction.GLOBAL))
        assertTrue(hierarchyScreenAllows(old, live(legacy()), HierarchyScreenAction.GLOBAL))
        assertTrue(hierarchyScreenAllows(entry(legacy()), live(a), HierarchyScreenAction.GLOBAL))
        for (now in listOf(live(b, Any()), live(b, null), live(b, tab = false),
            live(b, inbound = true), live(b, resumed = false), live(b, priority = false))) {
            assertFalse(hierarchyScreenAllows(old, now, HierarchyScreenAction.GLOBAL))
        }
        assertFalse(hierarchyScreenAllows(entry(legacy(), null), live(a), HierarchyScreenAction.GLOBAL))
    }

    @Test fun rapidExplicitSearchUsesSameWrapperRatherThanWholeSnapshot() {
        val a = explicit()
        val e = entry(a)
        val b = a.copy(keyword = "0", loading = true, visibleRowsScope = null)
        val c = b.copy(keyword = "00123")
        assertTrue(hierarchyScreenAllows(e, live(b), HierarchyScreenAction.SEARCH))
        assertTrue(hierarchyScreenAllows(e, live(c), HierarchyScreenAction.SEARCH))
        assertFalse(hierarchyScreenAllows(e, live(c), HierarchyScreenAction.DISCRETE))
        val equal = selection()
        assertEquals(a.hierarchySelection, equal)
        assertNotSame(a.hierarchySelection, equal)
        assertFalse(hierarchyScreenAllows(e, live(c.copy(hierarchySelection = equal)), HierarchyScreenAction.SEARCH))
        assertFalse(hierarchyScreenAllows(e, live(legacy()), HierarchyScreenAction.SEARCH))
        assertFalse(hierarchyScreenAllows(entry(legacy()), live(a), HierarchyScreenAction.SEARCH))
        assertFalse(hierarchyScreenAllows(e, live(c, Any()), HierarchyScreenAction.SEARCH))
        assertFalse(hierarchyScreenAllows(e, live(c, inbound = true), HierarchyScreenAction.SEARCH))
        assertFalse(hierarchyScreenAllows(e, live(c, priority = false), HierarchyScreenAction.SEARCH))
    }

    @Test fun genuineExistingModalRetainsOwnerAndExplicitLifetimeWithoutStockScopeBinding() {
        val a = explicit()
        val e = entry(a)
        // The current existing modal has its own priority, not NONE.
        assertTrue(hierarchyScreenAllowsExistingModal(e, live(a.copy(), priority = false), true))
        assertTrue(hierarchyScreenAllowsExistingModal(e, live(legacy(), priority = false), true))
        assertFalse(hierarchyScreenAllowsExistingModal(e, live(a), false))
        assertFalse(hierarchyScreenAllowsExistingModal(e, live(a, Any()), true))
        assertFalse(hierarchyScreenAllowsExistingModal(e, live(a, tab = false), true))
        assertFalse(hierarchyScreenAllowsExistingModal(e, live(a, inbound = true), true))
        assertFalse(hierarchyScreenAllowsExistingModal(e, live(a, resumed = false), true))
        assertTrue(hierarchyScreenAllowsExistingModal(entry(legacy(), null),
            live(legacy(), null, tab = false, inbound = true, resumed = false), false))
    }

    @Test fun explicitDiscreteActionsNeverAdoptNewSnapshotAcrossModes() {
        val a = explicit()
        assertTrue(hierarchyScreenAllows(entry(a), live(a), HierarchyScreenAction.DISCRETE))
        assertFalse(hierarchyScreenAllows(entry(a), live(a.copy()), HierarchyScreenAction.DISCRETE))
        assertFalse(hierarchyScreenAllows(entry(a), live(legacy()), HierarchyScreenAction.DISCRETE))
        assertFalse(hierarchyScreenAllows(entry(legacy()), live(a), HierarchyScreenAction.DISCRETE))
        assertFalse(hierarchyScreenAllows(entry(a), live(a, Any()), HierarchyScreenAction.DISCRETE))
    }

    @Test fun explicitRowMembershipCanonicalBindingAndStaleActionGuard() {
        val a = explicit()
        val e = entry(a)
        val equal = a.items.first().copy()
        val bound = requireNotNull(hierarchyScreenRow(e, equal, JournalRowSource.ACTIVE))
        assertSame(a.items.first(), bound.row)
        assertTrue(hierarchyScreenAllowsRow(e, bound, live(a)))
        assertFalse(hierarchyScreenAllowsRow(e, ItemJournalEntry(a, equal, JournalRowSource.ACTIVE, epoch), live(a)))
        assertFalse(hierarchyScreenAllowsRow(e, bound, live(a.copy())))
        assertFalse(hierarchyScreenAllowsRow(e, bound, live(legacy())))
        assertFalse(hierarchyScreenAllowsRow(entry(legacy()), null, live(a)))
        assertFalse(hierarchyScreenAllowsRow(e, bound, live(a, priority = false)))
        assertNull(hierarchyScreenRow(e, a.usedUp.first(), JournalRowSource.ACTIVE))
        val used = requireNotNull(hierarchyScreenRow(e, a.usedUp.first(), JournalRowSource.USED_UP))
        assertTrue(hierarchyScreenAllowsRow(e, used, live(a)))
        val hidden = a.copy(usedUpExpanded = false)
        val hiddenEntry = entry(hidden)
        assertFalse(hierarchyScreenAllowsRow(hiddenEntry, hierarchyScreenRow(hiddenEntry, hidden.usedUp.first(),
            JournalRowSource.USED_UP), live(hidden)))
        val both = a.copy(usedUp = a.usedUp + a.items.first())
        val bothEntry = entry(both)
        assertFalse(hierarchyScreenAllowsRow(bothEntry, hierarchyScreenRow(bothEntry, both.items.first(),
            JournalRowSource.ACTIVE), live(both)))
        for (bad in listOf(a.copy(loading = true), a.copy(filterLoadFailed = true),
            a.copy(collapsedRoots = setOf(1L)), a.copy(collapsedRoots = setOf(2L)))) {
            val be = entry(bad)
            assertFalse(hierarchyScreenAllowsRow(be, hierarchyScreenRow(be, bad.items.first(),
                JournalRowSource.ACTIVE), live(bad)))
        }
    }

    @Test fun canonicalGroupHeaderCanExpandItselfButNotHiddenSubgroup() {
        val a = explicit()
        val e = entry(a)
        val rendered = a.items.map { it.copy() }
        val root = requireNotNull(hierarchyScreenGroup(e, rendered, 1L))
        assertSame(a.items.first(), root.rows.first())
        assertTrue(hierarchyScreenAllowsGroup(e, root, live(a)))
        assertFalse(hierarchyScreenAllowsGroup(e, root, live(a.copy())))
        assertNull(hierarchyScreenGroup(e, rendered + rendered.first(), 1L))
        assertNull(hierarchyScreenGroup(e, rendered.take(1), 1L))
        assertFalse(hierarchyScreenAllowsGroup(e, HierarchyScreenGroup(e, 1L, null, root.rows.take(1)), live(a)))
        assertNull(hierarchyScreenGroup(e, rendered, 99L))
        assertNull(hierarchyScreenGroup(e, rendered, 1L, 99L))
        val closedRoot = a.copy(collapsedRoots = setOf(1L))
        val ce = entry(closedRoot)
        assertTrue(hierarchyScreenAllowsGroup(ce, hierarchyScreenGroup(ce, rendered, 1L), live(closedRoot)))
        assertFalse(hierarchyScreenAllowsGroup(ce, hierarchyScreenGroup(ce, rendered, 1L, 2L), live(closedRoot)))
        val closedSub = a.copy(collapsedRoots = setOf(2L))
        val se = entry(closedSub)
        assertTrue(hierarchyScreenAllowsGroup(se, hierarchyScreenGroup(se, rendered, 1L, 2L), live(closedSub)))
        assertTrue(hierarchyScreenAllowsUsedUpHeader(e, live(a)))
        assertFalse(hierarchyScreenAllowsUsedUpHeader(e, live(a.copy())))
        val none = a.copy(usedUp = emptyList())
        assertFalse(hierarchyScreenAllowsUsedUpHeader(entry(none), live(none)))
    }

    @Test fun rootChipSelectedAndEmptyPresentationDoNotTreatExplicitAsLegacyAll() {
        val old = legacy().copy(items = emptyList(), usedUp = emptyList())
        assertFalse(hierarchyShowsRootChips(old))
        assertTrue(hierarchyAllSelected(old))
        assertEquals(InventoryEmptyPresentation.FIRST_ITEM, hierarchyEmptyPresentation(old))
        val root = old.copy(selectedCat = 1L)
        assertTrue(hierarchyShowsRootChips(root))
        assertTrue(hierarchyRootSelected(root, 1L))
        assertFalse(hierarchyAllSelected(root))
        val selected = explicit().copy(items = emptyList(), usedUp = emptyList(),
            cats = listOf(CategoryStat(1L, "QA", null, 1, 1)))
        assertTrue(hierarchyShowsRootChips(selected))
        assertFalse(hierarchyAllSelected(selected))
        assertFalse(hierarchyRootSelected(selected, 1L))
        assertFalse(hierarchyRootSelected(selected, 2L))
        assertEquals(InventoryEmptyPresentation.FILTER_HINT, hierarchyEmptyPresentation(selected))
        assertEquals(InventoryEmptyPresentation.SHOW_ROWS, hierarchyEmptyPresentation(selected.copy(usedUp = listOf(row(3L, 0.0)))))
        assertEquals(InventoryEmptyPresentation.FILTER_HINT, hierarchyEmptyPresentation(old.copy(keyword = "0")))
    }

    @Test fun onlyTransientExplicitFailureOffersPassiveRetry() {
        val selected = explicit()
        for (failure in HierarchyFilterFailure.entries) {
            assertEquals(failure == HierarchyFilterFailure.READ_FAILED,
                hierarchyFailureCanRetry(selected.copy(hierarchyFailure = failure)))
        }
        assertFalse(hierarchyFailureCanRetry(selected))
        assertTrue(hierarchyFailureCanRetry(legacy().copy(filterLoadFailed = true)))
    }
}
