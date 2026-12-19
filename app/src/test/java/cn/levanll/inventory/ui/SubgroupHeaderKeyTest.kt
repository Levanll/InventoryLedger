package cn.levanll.inventory.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SubgroupHeaderKeyTest {
    @Test fun underscoreInDifferentLevelsDoesNotCollide() {
        assertNotEquals(subgroupHeaderKey("A", "B_C"), subgroupHeaderKey("A_B", "C"))
    }

    @Test fun repeatedAndUnicodeNamesProduceStableUniqueKeys() {
        val names = listOf("A", "B_C", "A_B", "C", "A:1", "中😀", "_", "0", "")
        val keys = names.flatMap { root -> names.map { subgroupHeaderKey(root, it) } }
        assertEquals(names.size * names.size, keys.toSet().size)
        assertEquals("h2_3:中😀A:1", subgroupHeaderKey("中😀", "A:1"))
    }
}
