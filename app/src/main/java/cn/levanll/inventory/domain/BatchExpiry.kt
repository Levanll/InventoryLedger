package cn.levanll.inventory.domain

import cn.levanll.inventory.data.entity.ItemEntity

/** Incoming dates have already been normalized and validated by inbound. */
internal data class BatchExpiry(
    val enabled: Boolean,
    val productionDate: Long?,
    val shelfLifeDays: Int?
)

internal fun expiryForAppend(item: ItemEntity, incoming: BatchExpiry): BatchExpiry {
    if (item.quantity <= 0) return incoming

    val existing = BatchExpiry(item.expiryEnabled, item.productionDate, item.shelfLifeDays)
    if (!existing.enabled && !incoming.enabled) return existing

    // Use the existing model's expiry calculation, without changing date semantics.
    val currentDeadline = item.expiryAt()
    val incomingDeadline = item.copy(
        expiryEnabled = incoming.enabled,
        productionDate = incoming.productionDate,
        shelfLifeDays = incoming.shelfLifeDays
    ).expiryAt()
    if (currentDeadline != null && currentDeadline == incomingDeadline) return existing

    throw AppException(
        ErrCode.EXPIRY_BATCH_CONFLICT,
        "到期日或保质期设置不同，请另建批次",
        mapOf("existingSpec" to item.spec.trim()),
        en = "The expiry date or tracking setting differs; create a separate lot"
    )
}
