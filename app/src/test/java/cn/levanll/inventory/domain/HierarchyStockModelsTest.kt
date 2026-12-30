package cn.levanll.inventory.domain

import cn.levanll.inventory.data.dao.ItemWithCategory
import org.junit.Assert.*
import org.junit.Test

class HierarchyStockModelsTest {
    private fun segment(id: Long, name: String = "QA-$id") = HierarchyPathSegment(id, name)
    private fun scope() = requireNotNull(HierarchyStockScope.create(2, listOf(segment(1), segment(2))))
    private fun row(id: Long, categoryId: Long? = 2L, qty: Double = 1.0) = ItemWithCategory(
        id = id, name = "QA", spec = "", unit = "件", barcode = null, categoryId = categoryId,
        quantity = qty, lowThreshold = 0.0, imageUri = null, note = null,
        createdAt = 1L, updatedAt = 1L, catL1 = null, catL2 = null, catL3 = null,
        catL1Id = null, catL2Id = null, expiryEnabled = false, productionDate = null,
        shelfLifeDays = null, expiryAt = null, daysLeft = null
    )

    @Test fun rawScopeRejectsMalformedIdsPathAndNameBytes() {
        val valid = listOf(segment(1), segment(2))
        for ((id, path) in listOf(
            0L to valid, 1L to valid, 2L to emptyList(), 2L to listOf(segment(0), segment(2)),
            2L to listOf(segment(2), segment(2)), 2L to listOf(segment(1), segment(3), segment(4), segment(2)),
            2L to listOf(segment(1, " "), segment(2)), 2L to listOf(segment(1, "\ud800"), segment(2)),
            2L to listOf(segment(1, "a\u0000b"), segment(2)),
            2L to listOf(segment(1, "界".repeat(1366)), segment(2))
        )) assertNull(HierarchyStockScope.create(id, path))
        assertNotNull(HierarchyStockScope.create(2, listOf(segment(1, "界".repeat(1365) + "x"), segment(2))))
    }

    @Test fun exactRawPathIncludesAncestorIdsAndNamesButNotSort() {
        val path = listOf(segment(1, "食品 / A"), segment(2, " 米 "))
        val scope = requireNotNull(HierarchyStockScope.create(2, path))
        val chosen = ObservedHierarchyCategory(2, 1, 2, 0, " 米 ")
        assertTrue(scope.matches(HierarchyCategory(chosen.copy(sort = Int.MAX_VALUE), path)))
        assertFalse(scope.matches(HierarchyCategory(chosen, listOf(segment(1, "食品"), path[1]))))
        assertFalse(scope.matches(HierarchyCategory(chosen, listOf(segment(3, "食品 / A"), path[1]))))
        assertFalse(scope.matches(HierarchyCategory(chosen, listOf(path[0], segment(2, "米")))))
        assertEquals(scope, HierarchyStockScope.create(2, path.toList()))
        assertEquals(scope.hashCode(), HierarchyStockScope.create(2, path.toList())!!.hashCode())
        assertNotEquals(scope, HierarchyStockScope.create(2, listOf(segment(3, "食品 / A"), path[1])))
    }

    @Test fun scopeOwnsIndependentImmutableCopy() {
        val source = mutableListOf(segment(1), segment(2))
        val scope = requireNotNull(HierarchyStockScope.create(2, source))
        source.clear()
        assertEquals(listOf(1L, 2L), scope.path.map { it.id })
        cannotClear(scope.path)
    }

    @Test fun descendantIdsRequireExactNonemptyUniqueSelectedBound() {
        val s = scope()
        assertTrue(validHierarchyDescendants(s, listOf(2L)))
        assertTrue(validHierarchyDescendants(s, (1L..500L).toList()))
        for (ids in listOf(emptyList(), listOf(1L), listOf(0L, 2L), listOf(-1L, 2L),
            listOf(2L, 2L), (1L..501L).toList())) assertFalse(validHierarchyDescendants(s, ids))
    }

    @Test fun activeLookaheadAndUsedUpMembershipAreValidatedWithoutPartialResults() {
        val s = scope(); val descendants = listOf(2L, 3L)
        val first = (1L..100L).map { row(it, if (it % 2 == 0L) 2L else 3L) }
        val used = listOf(row(202L, 3L, 0.0), row(203L, 2L, -1.0))
        fun result(a: List<ItemWithCategory>, u: List<ItemWithCategory> = used) =
            hierarchyStockResult(s, descendants, a, u, 100, 123L)
        val full = requireNotNull(result(first + row(101L)))
        assertEquals(first, full.active.rows)
        assertTrue(full.active.hasMore)
        assertEquals(used, full.usedUp)
        assertEquals(123L, full.asOfMillis)
        assertFalse(requireNotNull(result(first)).active.hasMore)
        assertNull(result(first + row(101L, 9L)))
        assertNull(result(first + row(101L, null)))
        assertNull(result(first + row(100L)))
        assertNull(result(first + row(202L))) // hidden active row overlaps used-up
        assertNull(result(first, used + row(202L, 3L, 0.0)))
        assertNull(result(first, used + row(1L, 2L, 0.0)))
        assertNull(result(first, used + row(303L, 9L, 0.0)))
        assertNull(result(first, used + row(303L, null, 0.0)))
        assertNull(result(first, used + row(0L, 2L, 0.0)))
    }

    @Test fun invalidWindowAndOversizedActiveNeverPublish() {
        val s = scope()
        val a = (1L..102L).map { row(it) }
        for (limit in listOf(0, 99, 101, 501, 600)) {
            assertNull(hierarchyStockResult(s, listOf(2L), emptyList(), emptyList(), limit, 1L))
        }
        assertNull(hierarchyStockResult(s, listOf(2L), a, emptyList(), 100, 1L))
        assertNull(hierarchyStockResult(s, listOf(3L), emptyList(), emptyList(), 100, 1L))
    }

    @Test fun readyEmptyAndUnpagedUsedUpRemainDistinctAndReadOnly() {
        val s = scope()
        val empty = requireNotNull(hierarchyStockResult(s, listOf(2L), emptyList(), emptyList(), 100, 1L))
        assertTrue(empty.active.rows.isEmpty()); assertFalse(empty.active.hasMore); assertTrue(empty.usedUp.isEmpty())
        val active = mutableListOf(row(1))
        val used = (2L..503L).map { row(it, qty = 0.0) }.toMutableList()
        val result = requireNotNull(hierarchyStockResult(s, listOf(2L), active, used, 100, 1L))
        active.clear(); used.clear()
        assertEquals(1, result.active.rows.size)
        assertEquals(502, result.usedUp.size)
        cannotClear(result.active.rows); cannotClear(result.usedUp)
    }

    private fun cannotClear(list: List<*>) {
        try {
            (list as MutableList<*>).clear()
            fail("mutable observation")
        } catch (_: UnsupportedOperationException) {
            // The defensive copy is read-only.
        }
    }
}
