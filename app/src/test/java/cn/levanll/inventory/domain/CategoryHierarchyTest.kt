package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class CategoryHierarchyTest {
    private fun row(id: Long, parent: Long? = null, depth: Int = 1,
                    sort: Int = 100, name: String = "QA-$id") =
        ObservedHierarchyCategory(id, parent, depth, sort, name)

    private fun ready(rows: List<ObservedHierarchyCategory>): CategoryHierarchy =
        (CategoryHierarchy.fromObserved(rows) as CategoryHierarchyObservation.Ready).hierarchy

    private fun ids(graph: CategoryHierarchy) = graph.rows.map { it.category.id }

    @Test fun exactZeroFiveHundredAndLookaheadNeverReturnPartialTree() {
        assertTrue(ready(emptyList()).rows.isEmpty())
        val rows = (1L..500L).map { row(it) }
        assertEquals(500, ready(rows).rows.size)
        assertEquals(CategoryHierarchyObservation.TooMany, CategoryHierarchy.fromObserved(rows + row(501)))
    }

    @Test fun deterministicDepthFirstSiblingSortAndIdTiesUseComparisons() {
        val rows = listOf(row(7, 5, 3, Int.MIN_VALUE), row(2, sort = Int.MAX_VALUE),
            row(5, 1, 2, 8), row(4, 1, 2, 8), row(1, sort = Int.MIN_VALUE),
            row(6, 4, 3, Int.MAX_VALUE), row(9, 2, 2, 0))
        val graph = ready(rows)
        assertEquals(listOf(1L, 4L, 6L, 5L, 7L, 2L, 9L), ids(graph))
        assertEquals(ids(graph), ids(ready(rows.reversed())))
    }

    @Test fun exactSubtreeIncludesSelfChildrenAndLeavesButNotSiblings() {
        val graph = ready(listOf(row(1), row(2), row(3, 1, 2), row(4, 1, 2), row(5, 3, 3)))
        fun selected(id: Long) = graph.select(id) as HierarchySelection.Ready
        assertEquals(listOf(1L, 3L, 5L, 4L), selected(1).descendantIds)
        assertEquals(listOf(3L, 5L), selected(3).descendantIds)
        assertEquals(listOf(5L), selected(5).descendantIds)
        assertEquals(listOf(2L), selected(2).descendantIds)
        assertEquals(HierarchySelection.Unavailable, graph.select(99))
        assertEquals(HierarchySelection.Unavailable, graph.select(0))
    }

    @Test fun duplicateLabelsAndPathSeparatorsRetainExactRawIdentity() {
        val rows = listOf(row(1, name = "食品 / A"), row(2, name = "食品 / A"),
            row(3, 1, 2, name = "米"), row(4, 2, 2, name = "米"), row(5, name = " QA "))
        val graph = ready(rows)
        val a = (graph.select(3) as HierarchySelection.Ready).selected.path
        val b = (graph.select(4) as HierarchySelection.Ready).selected.path
        assertEquals(listOf("食品 / A", "米"), a.map { it.name })
        assertEquals(a.map { it.name }, b.map { it.name })
        assertEquals(listOf(1L, 3L), a.map { it.id })
        assertEquals(listOf(2L, 4L), b.map { it.id })
        assertEquals(" QA ", (graph.select(5) as HierarchySelection.Ready).selected.category.name)
    }

    @Test fun malformedWholeGraphRejectsEvenIfOtherRootsAreValid() {
        val valid = row(99)
        for (bad in listOf(
            listOf(row(0)), listOf(row(-1)), listOf(row(1), row(1)),
            listOf(row(1, 0, 2)), listOf(row(1, -2, 2)), listOf(row(1, 50, 2)),
            listOf(row(1, depth = 2)), listOf(row(1, depth = 0)),
            listOf(row(1), row(2, 1, 3)), listOf(row(1), row(2, 1, 2), row(3, 2, 3), row(4, 3, 4)),
            listOf(row(1, 1, 2)), listOf(row(1, 2, 2), row(2, 1, 3))
        )) {
            assertEquals(CategoryHierarchyObservation.Unsupported, CategoryHierarchy.fromObserved(listOf(valid) + bad))
        }
    }

    @Test fun strictUtf8AndExactNameByteBoundRejectInvalidAndNul() {
        val exact = "界".repeat(1365) + "x"
        assertEquals(4096, exact.toByteArray(Charsets.UTF_8).size)
        assertEquals(exact, hierarchyDecodedName(exact.toByteArray()))
        assertNull(hierarchyDecodedName((exact + "x").toByteArray()))
        assertNull(hierarchyDecodedName(byteArrayOf(0x80.toByte())))
        assertNull(hierarchyDecodedName(byteArrayOf(0xc0.toByte(), 0x80.toByte())))
        assertNull(hierarchyDecodedName(byteArrayOf(65, 0, 66)))
        assertNull(hierarchyDecodedName("   ".toByteArray()))
        for (name in listOf("", "  ", "x\u0000y", "\ud800", exact + "x")) {
            assertEquals(CategoryHierarchyObservation.Unsupported, CategoryHierarchy.fromObserved(listOf(row(1, name = name))))
        }
        assertEquals(exact, ready(listOf(row(1, name = exact))).rows.single().category.name)
    }

    @Test fun aggregateExactByteLimitAndOverflowAreDistinctFromEmpty() {
        val text = "x".repeat(HIERARCHY_NAME_BYTES)
        val exact = (1L..256L).map { row(it, name = text) }
        assertEquals(256, ready(exact).rows.size)
        assertEquals(CategoryHierarchyObservation.TooMuchText,
            CategoryHierarchy.fromObserved(exact + row(257, name = "x")))
    }

    @Test fun returnedRowsPathsAndSubtreeAreIndependentReadOnlyCopies() {
        val source = mutableListOf(row(1), row(2, 1, 2))
        val graph = ready(source)
        source.clear()
        assertEquals(listOf(1L, 2L), ids(graph))
        val chosen = graph.select(1) as HierarchySelection.Ready
        fun cannotClear(list: List<*>) {
            try {
                (list as MutableList<*>).clear()
                fail("mutable snapshot")
            } catch (_: UnsupportedOperationException) {
                // Expected: the owned immutable copies reject mutation.
            }
        }
        cannotClear(graph.rows)
        cannotClear(graph.rows.last().path)
        cannotClear(chosen.descendantIds)
        assertEquals(listOf(1L, 2L), (graph.select(1) as HierarchySelection.Ready).descendantIds)
    }
}
