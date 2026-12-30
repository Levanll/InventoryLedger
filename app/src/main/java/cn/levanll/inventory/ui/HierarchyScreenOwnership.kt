package cn.levanll.inventory.ui

import cn.levanll.inventory.data.dao.ItemWithCategory

/** Capture once per composition. Legacy-to-legacy actions keep their existing
 * admission rules; these helpers add the explicit hierarchy context only.
 */
internal class HierarchyScreenEntry(val displayed: InventoryUiState, val epoch: Any?)
internal class HierarchyScreenLive(
    val current: InventoryUiState,
    val epoch: Any?,
    val inventoryShowing: Boolean,
    val inboundShowing: Boolean,
    val resumed: Boolean,
    val priorityClear: Boolean
)

internal enum class HierarchyScreenAction { GLOBAL, DISCRETE, SEARCH }

private fun involvesHierarchy(entry: HierarchyScreenEntry, live: HierarchyScreenLive): Boolean =
    entry.displayed.hierarchySelection != null || live.current.hierarchySelection != null

/** Existing modal action is a direct callback, not an already-authorized
 * async outcome. Its own owner/priority is verified by the caller. In explicit
 * context it must also come from this resumed visible inventory lifetime. */
internal fun hierarchyScreenAllowsExistingModal(
    entry: HierarchyScreenEntry, live: HierarchyScreenLive, genuineCurrentDecision: Boolean
): Boolean = !involvesHierarchy(entry, live) ||
    (genuineCurrentDecision && entry.epoch != null && entry.epoch === live.epoch &&
        live.resumed && live.inventoryShowing && !live.inboundShowing)

internal fun hierarchyScreenAllows(
    entry: HierarchyScreenEntry, live: HierarchyScreenLive, action: HierarchyScreenAction
): Boolean {
    if (!involvesHierarchy(entry, live)) return true
    if (entry.epoch == null || entry.epoch !== live.epoch || !live.resumed ||
        !live.inventoryShowing || live.inboundShowing || !live.priorityClear) return false
    return when (action) {
        // Recent, Add and review controls remain global; a different query
        // snapshot is not by itself a reason to reject a global action.
        HierarchyScreenAction.GLOBAL -> true
        HierarchyScreenAction.DISCRETE -> entry.displayed === live.current
        // Multiple legitimate text events may arrive before recomposition.
        // Same wrapper identity survives keyword copies, unlike a fresh pick.
        HierarchyScreenAction.SEARCH -> entry.displayed.hierarchySelection != null &&
            entry.displayed.hierarchySelection === live.current.hierarchySelection
    }
}

/** Canonical binding at composition, including remembered equal row values. */
internal fun hierarchyScreenRow(
    entry: HierarchyScreenEntry, rendered: ItemWithCategory, source: JournalRowSource
): ItemJournalEntry? = journalEntryForRenderedRow(entry.displayed, rendered, source, entry.epoch)

internal fun hierarchyScreenAllowsRow(
    entry: HierarchyScreenEntry, rendered: ItemJournalEntry?, live: HierarchyScreenLive
): Boolean {
    if (!involvesHierarchy(entry, live)) return true
    return hierarchyScreenAllows(entry, live, HierarchyScreenAction.DISCRETE) &&
        rendered != null && rendered.displayed === entry.displayed &&
        rendered.lifecycleEpoch === entry.epoch && ownsJournalEntry(rendered, live.current)
}

internal class HierarchyScreenGroup(
    val entry: HierarchyScreenEntry, val rootId: Long, val subId: Long?, val rows: List<ItemWithCategory>
)

/** A group may itself be collapsed; its header remains eligible to expand.
 * A subgroup of a collapsed root is not rendered/eligible.
 */
internal fun hierarchyScreenGroup(
    entry: HierarchyScreenEntry, rendered: List<ItemWithCategory>, rootId: Long?, subId: Long? = null
): HierarchyScreenGroup? {
    if (rootId == null || rootId <= 0L || (subId != null && subId <= 0L) || rendered.isEmpty()) return null
    val ids = HashSet<Long>()
    val canonical = rendered.map { row ->
        if (!ids.add(row.id) || row.id <= 0L) return null
        entry.displayed.items.singleOrNull { it.id == row.id }
            ?.takeIf { it == row && it.catL1Id == rootId && (subId == null || it.catL2Id == subId) }
            ?: return null
    }
    val exactGroup = entry.displayed.items.filter {
        it.catL1Id == rootId && (subId == null || it.catL2Id == subId)
    }
    if (canonical.size != exactGroup.size || exactGroup.any { member -> canonical.none { it === member } }) return null
    return HierarchyScreenGroup(entry, rootId, subId, canonical)
}

internal fun hierarchyScreenAllowsGroup(
    entry: HierarchyScreenEntry, group: HierarchyScreenGroup?, live: HierarchyScreenLive
): Boolean {
    if (!involvesHierarchy(entry, live)) return true
    if (!hierarchyScreenAllows(entry, live, HierarchyScreenAction.DISCRETE) || group == null ||
        group.entry !== entry || !live.current.ownsVisibleRows || live.current.loading || live.current.filterLoadFailed ||
        (group.subId != null && group.rootId in live.current.collapsedRoots)) return false
    val exactGroup = live.current.items.filter {
        it.catL1Id == group.rootId && (group.subId == null || it.catL2Id == group.subId)
    }
    return group.rootId > 0L && (group.subId == null || group.subId > 0L) &&
        group.rows.isNotEmpty() && group.rows.size == exactGroup.size &&
        group.rows.map { it.id }.toSet().size == group.rows.size &&
        exactGroup.all { member -> group.rows.any { it === member } } &&
        group.rows.all { row ->
            live.current.items.singleOrNull { it.id == row.id } === row &&
                live.current.usedUp.none { it.id == row.id }
        }
}

internal fun hierarchyScreenAllowsUsedUpHeader(entry: HierarchyScreenEntry, live: HierarchyScreenLive): Boolean =
    !involvesHierarchy(entry, live) || (hierarchyScreenAllows(entry, live, HierarchyScreenAction.DISCRETE) &&
        live.current.ownsVisibleRows && !live.current.loading && !live.current.filterLoadFailed &&
        live.current.usedUp.isNotEmpty())

internal fun hierarchyShowsRootChips(state: InventoryUiState): Boolean =
    state.cats.size >= 2 || state.selectedCat != null || state.hierarchySelection != null

internal fun hierarchyAllSelected(state: InventoryUiState): Boolean =
    state.selectedCat == null && state.hierarchySelection == null

internal fun hierarchyRootSelected(state: InventoryUiState, id: Long): Boolean =
    state.hierarchySelection == null && state.selectedCat == id

internal fun hierarchyEmptyPresentation(state: InventoryUiState): InventoryEmptyPresentation =
    inventoryEmptyPresentation(state.items.isNotEmpty(), state.usedUp.isNotEmpty(), state.keyword,
        state.selectedCat ?: state.hierarchySelection?.selectedId)

internal fun hierarchyFailureCanRetry(state: InventoryUiState): Boolean =
    state.hierarchySelection == null || state.hierarchyFailure == HierarchyFilterFailure.READ_FAILED
