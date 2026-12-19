package cn.levanll.inventory.ui

import cn.levanll.inventory.i18n.Lang
import org.junit.Assert.assertEquals
import org.junit.Test

class StockStepAccessibilityTest {
    @Test
    fun chineseActionsDisambiguateTwoLotsOfTheSameVisibleName() {
        assertEquals("增加库存：牛奶（小批次）", stockStepAccessibilityLabel("牛奶", "小批次", true, Lang.ZH))
        assertEquals("减少库存：牛奶（小批次）", stockStepAccessibilityLabel("牛奶", "小批次", false, Lang.ZH))
        assertEquals("增加库存：牛奶（大批次）", stockStepAccessibilityLabel("牛奶", "大批次", true, Lang.ZH))
        assertEquals("减少库存：牛奶（大批次）", stockStepAccessibilityLabel("牛奶", "大批次", false, Lang.ZH))
    }

    @Test
    fun englishActionsDisambiguateTwoLotsOfTheSameVisibleName() {
        assertEquals("Add stock: Milk (Small lot)", stockStepAccessibilityLabel("Milk", "Small lot", true, Lang.EN))
        assertEquals("Remove stock: Milk (Small lot)", stockStepAccessibilityLabel("Milk", "Small lot", false, Lang.EN))
        assertEquals("Add stock: Milk (Large lot)", stockStepAccessibilityLabel("Milk", "Large lot", true, Lang.EN))
        assertEquals("Remove stock: Milk (Large lot)", stockStepAccessibilityLabel("Milk", "Large lot", false, Lang.EN))
    }

    @Test
    fun blankSpecsAreOmittedAndBlankNamesHaveAnHonestFallback() {
        assertEquals("Add stock: Milk", stockStepAccessibilityLabel(" Milk ", "  ", true, Lang.EN))
        assertEquals("减少库存：牛奶", stockStepAccessibilityLabel(" 牛奶 ", "", false, Lang.ZH))
        assertEquals("Add stock: item", stockStepAccessibilityLabel("", "", true, Lang.EN))
        assertEquals("减少库存：商品", stockStepAccessibilityLabel(" ", "", false, Lang.ZH))
    }
}
