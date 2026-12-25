package cn.levanll.inventory.domain

/** Raw stock units, not translated labels or inferred conversion factors. */
internal fun knownInboundUnit(unit: String): Boolean = unit in Constants.UNITS

internal fun requireKnownInboundUnit(unit: String) {
    if (!knownInboundUnit(unit)) throw inboundUnitUnverified()
}

internal fun requireReadableInboundUnit(id: Long, unit: String, quantity: Double) {
    if (id <= 0L || !quantity.isFinite() || !knownInboundUnit(unit)) throw inboundUnitUnverified()
}

internal fun inboundUnitUnverified() = AppException(
    ErrCode.INBOUND_UNIT_UNVERIFIED,
    "无法确认商品单位或数量，未入库。请取消并核对库存商品。",
    en = "The item's unit or quantity could not be verified. Nothing was added. Cancel and check the inventory item."
)

internal fun inboundUnitMismatch() = AppException(
    ErrCode.INBOUND_UNIT_MISMATCH,
    "本次单位与库存单位不同，未入库。请取消并重新选择商品、核对单位及数量。",
    en = "The entry unit differs from the stock unit. Nothing was added. Cancel, reselect the item and check the unit and quantity."
)
