package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.Constants
import cn.levanll.inventory.domain.round2

internal data class QuickStockRemoval(val amount: Double, val isPartialStep: Boolean)

/** Use the exact amount shown for this row; the existing stock transaction rechecks availability. */
internal fun planQuickStockRemoval(quantity: Double, step: Double): QuickStockRemoval? {
    if (!quantity.isFinite() || quantity <= 0.0 || quantity > Constants.QTY_MAX) return null
    if (!step.isFinite() || step <= 0.0 || step > Constants.QTY_MAX) return null
    if (quantity >= step) return QuickStockRemoval(step, isPartialStep = false)
    if (step != 10.0 || round2(quantity) != quantity) return null
    return QuickStockRemoval(quantity, isPartialStep = true)
}
