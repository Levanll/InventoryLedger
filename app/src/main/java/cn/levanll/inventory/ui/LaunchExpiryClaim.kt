package cn.levanll.inventory.ui

import cn.levanll.inventory.data.dao.ItemWithCategory

/**
 * One claim for a ViewModel's launch-expiry decision. Main-dispatcher confined.
 * Results are immutable snapshots, published by the caller on Main only.
 */
internal class LaunchExpiryClaim {
    private var owner: Any? = null

    fun claim(): Any? {
        if (owner != null) return null
        return Any().also { owner = it }
    }

    private fun canPublish(token: Any, live: Boolean, current: InventoryUiState): Boolean =
        live && token === owner && current.launchExpiryDecision == LaunchExpiryDecision.PENDING

    fun resolved(
        token: Any, live: Boolean, current: InventoryUiState, expired: List<ItemWithCategory>
    ): InventoryUiState? =
        if (canPublish(token, live, current)) current.copy(
            expiredOnLaunch = expired,
            expiredDialogShown = true,
            launchExpiryDecision = LaunchExpiryDecision.RESOLVED
        ) else null

    fun unavailable(token: Any, live: Boolean, current: InventoryUiState): InventoryUiState? =
        if (canPublish(token, live, current)) current.copy(
            expiredDialogShown = false,
            launchExpiryDecision = LaunchExpiryDecision.UNAVAILABLE
        ) else null
}
