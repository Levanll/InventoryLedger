package cn.levanll.inventory.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class InventoryRefreshGateTest {
    @Test
    fun olderResultsCannotOverwriteTheNewFilter() {
        val gate = InventoryRefreshGate()
        val published = mutableListOf<Pair<String, Long?>>()
        val prior = gate.begin("A", 1L)
        val current = gate.begin("B", null)

        gate.publishIfCurrent(current) { published += current.keyword to current.categoryId }
        gate.publishIfCurrent(prior) { published += prior.keyword to prior.categoryId }

        assertEquals(listOf("B" to null), published)
        assertEquals("A" to 1L, prior.keyword to prior.categoryId)
    }

    @Test
    fun returningToTheSameFilterDoesNotReviveItsEarlierRequest() {
        val gate = InventoryRefreshGate()
        val first = gate.begin("A", 1L)
        val second = gate.begin("B", 2L)
        val third = gate.begin("A", 1L)
        val published = mutableListOf<Int>()

        gate.publishIfCurrent(first) { published += 1 }
        gate.publishIfCurrent(third) { published += 3 }
        gate.publishIfCurrent(second) { published += 2 }

        assertEquals(listOf(3), published)
    }

    @Test
    fun staleFailuresAreSuppressedButCurrentFailureCanPublish() {
        val gate = InventoryRefreshGate()
        val stale = gate.begin("A", 1L)
        val current = gate.begin("B", 2L)
        val displayed = mutableListOf<String>()

        gate.publishIfCurrent(stale) { displayed += "stale failure" }
        gate.publishIfCurrent(current) { displayed += "current failure" }
        gate.publishIfCurrent(stale) { displayed += "late stale failure" }

        assertEquals(listOf("current failure"), displayed)
    }
}
