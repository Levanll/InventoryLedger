package cn.levanll.inventory.ui

/**
 * Width is the available header content width after the horizontal inset.
 * Reserve extra space as the actual font scale grows so long bilingual
 * labels do not crowd the title. Stacked mode still uses expandable rows.
 */
internal fun statsHeaderStacks(contentWidthDp: Float, fontScale: Float): Boolean {
    if (!contentWidthDp.isFinite() || contentWidthDp <= 0f ||
        !fontScale.isFinite() || fontScale <= 0f) return true
    return contentWidthDp < 380f * fontScale.coerceAtLeast(1f)
}
