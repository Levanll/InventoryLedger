package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.HierarchyCategory
import cn.levanll.inventory.domain.HierarchyPathSegment
import cn.levanll.inventory.domain.HierarchyStockScope

/** UI-facing value with immutable exact raw path identity; construction stays internal. */
class HierarchyFilterSelection private constructor(internal val scope: HierarchyStockScope) {
    val selectedId: Long get() = scope.selectedId
    internal val rawPath: List<HierarchyPathSegment> get() = scope.path

    override fun equals(other: Any?): Boolean =
        other is HierarchyFilterSelection && scope == other.scope

    override fun hashCode(): Int = scope.hashCode()

    companion object {
        internal fun from(row: HierarchyCategory): HierarchyFilterSelection? =
            HierarchyStockScope.create(row.category.id, row.path)?.let(::HierarchyFilterSelection)
    }
}

enum class HierarchyFilterFailure {
    SELECTION_UNAVAILABLE, TOO_MANY_CATEGORIES, TOO_MUCH_CATEGORY_TEXT, UNSUPPORTED, READ_FAILED, INVALID_REQUEST
}
