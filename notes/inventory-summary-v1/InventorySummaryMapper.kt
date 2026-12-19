package inventory.summary.prototype

private const val MAX_JSON_INTEGER = 9_007_199_254_740_991L
private const val FORMAT = "cn.levanll.inventory.summary"

internal data class StockSourceRow(
    val name: String,
    val spec: String,
    val unit: String,
    val quantity: Double,
    val categoryId: Long?,
    val deletedAtEpochMillis: Long?,
    val expiryAtEpochMillis: Long?
)

internal data class CategorySourceRow(val id: Long, val name: String, val parentId: Long?)

internal data class SummaryItem(
    val name: String,
    val spec: String,
    val unit: String,
    val quantity: Double,
    val categoryPath: List<String>,
    val expiryAtEpochMillis: Long?
)

internal data class InventorySummary(
    val format: String,
    val version: Int,
    val capturedAtEpochMillis: Long,
    val items: List<SummaryItem>
)

// Input is synthetic or supplied by the caller; expiry is the existing effective instant.
internal fun mapInventorySummary(
    capturedAtEpochMillis: Long,
    stock: List<StockSourceRow>,
    categories: List<CategorySourceRow>
): InventorySummary {
    require(capturedAtEpochMillis in 0..MAX_JSON_INTEGER) { "Capture timestamp out of range" }
    val byId = categories.associateBy(CategorySourceRow::id)
    require(byId.size == categories.size) { "Duplicate category ID" }

    val items = stock.mapNotNull { row ->
        if (row.deletedAtEpochMillis != null) return@mapNotNull null
        require(row.quantity.isFinite()) { "Non-finite stock quantity" }
        if (row.quantity <= 0.0) return@mapNotNull null
        require(row.name.isNotEmpty() && row.unit.isNotEmpty()) { "Missing item name or unit" }
        row.expiryAtEpochMillis?.let {
            require(it in -MAX_JSON_INTEGER..MAX_JSON_INTEGER) { "Expiry timestamp out of range" }
        }
        SummaryItem(
            row.name, row.spec, row.unit, row.quantity,
            categoryPath(row.categoryId, byId), row.expiryAtEpochMillis
        )
    }
    return InventorySummary(FORMAT, 1, capturedAtEpochMillis, items)
}

private fun categoryPath(id: Long?, byId: Map<Long, CategorySourceRow>): List<String> {
    val names = mutableListOf<String>()
    val seen = mutableSetOf<Long>()
    var cursor = id
    while (cursor != null) {
        require(seen.add(cursor)) { "Category ancestry cycle" }
        require(names.size < 3) { "Category ancestry exceeds three levels" }
        val category = requireNotNull(byId[cursor]) { "Category ancestry cannot be resolved" }
        require(category.name.isNotEmpty()) { "Missing category name" }
        names.add(category.name)
        cursor = category.parentId
    }
    return names.reversed()
}
