package cn.levanll.inventory.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryManageLayoutTest {
    @Test fun headerReservesBackTitleRootAndGaps() {
        // 48 back + 120 title + (52 root + 16 padding) + 8 gaps = 244.
        assertTrue(categoryManageHeaderInline(244, 120, 52, 48, 4, 8))
        assertFalse(categoryManageHeaderInline(243, 120, 52, 48, 4, 8))
        assertFalse(categoryManageHeaderInline(244, 160, 52, 48, 4, 8))
        // A short visible root label still needs a full 48px hit target.
        assertTrue(categoryManageHeaderInline(224, 120, 1, 48, 4, 8))
        assertFalse(categoryManageHeaderInline(223, 120, 1, 48, 4, 8))
    }

    @Test fun twoChildLevelActionsUseExactBoundaryAndReachableFallback() {
        // 80 + 16 rename; gap 4; 48 + 4 + 48 actions = 200.
        assertEquals(CategoryManageRowLayout.INLINE, categoryManageRowLayout(200, 80, 48, 4, 8, 2))
        assertEquals(CategoryManageRowLayout.ACTIONS_WRAPPED, categoryManageRowLayout(199, 80, 48, 4, 8, 2))
        assertEquals(CategoryManageRowLayout.ACTIONS_WRAPPED, categoryManageRowLayout(100, 80, 48, 4, 8, 2))
        assertEquals(CategoryManageRowLayout.ACTIONS_STACKED, categoryManageRowLayout(99, 80, 48, 4, 8, 2))
    }

    @Test fun thirdLevelReservesOnlyItsExistingDeleteAction() {
        assertEquals(CategoryManageRowLayout.INLINE, categoryManageRowLayout(148, 80, 48, 4, 8, 1))
        assertEquals(CategoryManageRowLayout.ACTIONS_WRAPPED, categoryManageRowLayout(147, 80, 48, 4, 8, 1))
        assertEquals(CategoryManageRowLayout.ACTIONS_WRAPPED, categoryManageRowLayout(48, 80, 48, 4, 8, 1))
        assertEquals(CategoryManageRowLayout.ACTIONS_STACKED, categoryManageRowLayout(47, 80, 48, 4, 8, 1))
    }

    @Test fun realMeasuredNamesAndMinimumRenameTargetDriveChoice() {
        assertEquals(CategoryManageRowLayout.INLINE, categoryManageRowLayout(152, 1, 48, 4, 8, 2))
        assertEquals(CategoryManageRowLayout.ACTIONS_WRAPPED, categoryManageRowLayout(151, 1, 48, 4, 8, 2))
        assertEquals(CategoryManageRowLayout.INLINE, categoryManageRowLayout(220, 100, 48, 4, 8, 2))
        assertEquals(CategoryManageRowLayout.ACTIONS_WRAPPED, categoryManageRowLayout(220, 180, 48, 4, 8, 2))
    }

    @Test fun invalidOrExtremeDimensionsNeverCreateFalseInlineFit() {
        assertFalse(categoryManageHeaderInline(0, 120, 52, 48, 4, 8))
        assertFalse(categoryManageHeaderInline(244, 0, 52, 48, 4, 8))
        assertFalse(categoryManageHeaderInline(244, 120, 52, 0, 4, 8))
        assertFalse(categoryManageHeaderInline(244, 120, 52, 48, -1, 8))
        assertFalse(categoryManageHeaderInline(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
        for (count in listOf(0, 3)) {
            assertEquals(CategoryManageRowLayout.ACTIONS_STACKED, categoryManageRowLayout(200, 80, 48, 4, 8, count))
        }
        assertEquals(CategoryManageRowLayout.ACTIONS_STACKED, categoryManageRowLayout(200, 0, 48, 4, 8, 2))
        assertEquals(CategoryManageRowLayout.ACTIONS_STACKED, categoryManageRowLayout(200, 80, 0, 4, 8, 2))
        assertEquals(CategoryManageRowLayout.ACTIONS_STACKED, categoryManageRowLayout(200, 80, 48, 4, -1, 2))
        assertEquals(CategoryManageRowLayout.ACTIONS_STACKED,
            categoryManageRowLayout(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, 2))
    }
}
