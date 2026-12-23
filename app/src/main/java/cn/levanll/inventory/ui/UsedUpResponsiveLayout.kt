package cn.levanll.inventory.ui

/** Width is the measured INNER used-up card width after its own padding. */
internal enum class UsedUpResponsiveLayout { NORMAL, COMPACT, STACKED }

internal fun usedUpResponsiveLayout(innerWidthDp: Float, fontScale: Float): UsedUpResponsiveLayout {
    // Unbounded/invalid dimensions cannot establish space for side-by-side controls.
    if (!innerWidthDp.isFinite() || !fontScale.isFinite() || innerWidthDp <= 0f || fontScale <= 0f ||
        innerWidthDp < 180f) return UsedUpResponsiveLayout.STACKED
    return if (innerWidthDp < 280f || (innerWidthDp < 400f && fontScale >= 1.3f) || fontScale >= 1.8f)
        UsedUpResponsiveLayout.COMPACT else UsedUpResponsiveLayout.NORMAL
}
