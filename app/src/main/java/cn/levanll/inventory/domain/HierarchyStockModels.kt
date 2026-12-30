package cn.levanll.inventory.domain

import cn.levanll.inventory.data.dao.ItemWithCategory
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Collections

/** Immutable raw selected path identity; never a cached descendant list. */
internal class HierarchyStockScope private constructor(
    val selectedId: Long,
    val path: List<HierarchyPathSegment>
) {
    fun matches(selected: HierarchyCategory): Boolean =
        selected.category.id == selectedId && selected.path == path

    override fun equals(other: Any?): Boolean =
        other is HierarchyStockScope && selectedId == other.selectedId && path == other.path

    override fun hashCode(): Int = 31 * selectedId.hashCode() + path.hashCode()

    companion object {
        fun create(selectedId: Long, path: List<HierarchyPathSegment>): HierarchyStockScope? {
            if (selectedId <= 0 || path.size !in 1..3) return null
            val owned = ArrayList(path)
            if (owned.size !in 1..3 || owned.last().id != selectedId || owned.map { it.id }.toSet().size != owned.size ||
                owned.any { it.id <= 0 || !validScopeName(it.name) }) return null
            return HierarchyStockScope(selectedId, Collections.unmodifiableList(owned))
        }

        private fun validScopeName(name: String): Boolean {
            if (name.length !in 1..HIERARCHY_NAME_BYTES || name.isBlank() || '\u0000' in name) return false
            return try {
                Charsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(name)).remaining() <= HIERARCHY_NAME_BYTES
            } catch (_: CharacterCodingException) {
                false
            }
        }
    }
}

internal sealed interface HierarchyStockObservation {
    /** A single point-in-time read, not a total count, future write authorization,
     * or validation of all item fields. Used-up retains its existing unpaged query. */
    data class Ready(
        val scope: HierarchyStockScope,
        val active: InventorySearchWindow<ItemWithCategory>,
        val usedUp: List<ItemWithCategory>,
        val asOfMillis: Long
    ) : HierarchyStockObservation

    data object InvalidRequest : HierarchyStockObservation
    data object SelectionUnavailable : HierarchyStockObservation
    data object TooManyCategories : HierarchyStockObservation
    data object TooMuchCategoryText : HierarchyStockObservation
    data object Unsupported : HierarchyStockObservation
    data object ReadFailed : HierarchyStockObservation
}

internal fun validHierarchyDescendants(scope: HierarchyStockScope, ids: List<Long>): Boolean =
    ids.size in 1..HIERARCHY_CATEGORY_LIMIT && scope.selectedId in ids &&
        ids.all { it > 0L } && ids.toSet().size == ids.size

/** Validate every returned row, including the active lookahead, before
 * publishing anything. No silent filtering, deduplication or reordering. */
internal fun hierarchyStockResult(
    scope: HierarchyStockScope,
    descendants: List<Long>,
    active: List<ItemWithCategory>,
    usedUp: List<ItemWithCategory>,
    limit: Int,
    asOfMillis: Long
): HierarchyStockObservation.Ready? {
    if (!InventoryWindowLimits.valid(limit) || active.size > limit + 1 ||
        !validHierarchyDescendants(scope, descendants)) return null
    val allowed = descendants.toHashSet()
    val ids = HashSet<Long>()
    for (row in active) {
        val categoryId = row.categoryId ?: return null
        if (row.id <= 0 || categoryId !in allowed || !ids.add(row.id)) return null
    }
    for (row in usedUp) {
        val categoryId = row.categoryId ?: return null
        if (row.id <= 0 || categoryId !in allowed || !ids.add(row.id)) return null
    }
    val window = boundedInventoryWindow(active, limit)
    return HierarchyStockObservation.Ready(
        scope,
        InventorySearchWindow(Collections.unmodifiableList(ArrayList(window.rows)), window.hasMore),
        Collections.unmodifiableList(ArrayList(usedUp)),
        asOfMillis
    )
}
