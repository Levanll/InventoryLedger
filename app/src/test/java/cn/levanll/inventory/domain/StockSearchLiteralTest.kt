package cn.levanll.inventory.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class StockSearchLiteralTest {
    @Test
    fun preservesBlankWhitespaceCaseUnicodeAndOtherCharacters() {
        for (keyword in listOf("", "   ", " a B ", "牛奶 🧂", "éÉ", "A\\B", "O'ats")) {
            assertEquals(keyword, escapeStockSearchLiteral(keyword))
        }
    }

    @Test
    fun quotesEachLikeWildcardAndTheEscapeCharacter() {
        assertEquals("!%", escapeStockSearchLiteral("%"))
        assertEquals("!_", escapeStockSearchLiteral("_"))
        assertEquals("!!", escapeStockSearchLiteral("!"))
        assertEquals("A!!B!_!%!!", escapeStockSearchLiteral("A!B_%!"))
        assertEquals("!!!!" + "!%!%" + "!_!_", escapeStockSearchLiteral("!!%%__"))
    }
}
