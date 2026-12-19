package inventory.summary.prototype

fun main() {
    val upper = 9_007_199_254_740_991L
    val now = 1_797_643_500_000L
    val milk = StockSourceRow("示例奶 ⚗️", "\"示例\"\\无糖", "升", 1.25, 3, null, now + 86_400_000)
    val uncategorized = StockSourceRow("Synthetic\nsample", "", "件", 2.0, null, null, null)
    val tree = listOf(
        CategorySourceRow(3, "乳制品", 2),
        CategorySourceRow(1, "食品", null),
        CategorySourceRow(2, "生鲜", 1)
    )
    var checks = 0

    fun verify(label: String, test: () -> Boolean) {
        check(test()) { "Failed: $label" }
        checks++
    }

    fun rejects(label: String, message: String, test: () -> Unit) {
        verify(label) {
            val failure = runCatching(test).exceptionOrNull()
            failure is IllegalArgumentException && failure.message == message
        }
    }

    fun map(rows: List<StockSourceRow>, categoryRows: List<CategorySourceRow> = tree) =
        mapInventorySummary(now, rows, categoryRows)

    val deleted = milk.copy(deletedAtEpochMillis = now, categoryId = 999)
    val zero = milk.copy(quantity = 0.0, categoryId = 999)
    val negative = milk.copy(quantity = -1.0, categoryId = 999)
    val snapshot = map(listOf(milk, deleted, zero, negative, uncategorized, milk))
    verify("header") {
        snapshot.format == "cn.levanll.inventory.summary" &&
            snapshot.version == 1 && snapshot.capturedAtEpochMillis == now
    }
    verify("skip deleted and nonpositive, preserve otherwise equal entries") { snapshot.items.size == 3 }
    verify("exact synthetic fixture projection and root-to-leaf path") {
        snapshot.items == listOf(
            SummaryItem(milk.name, milk.spec, "升", 1.25, listOf("食品", "生鲜", "乳制品"), milk.expiryAtEpochMillis),
            SummaryItem(uncategorized.name, "", "件", 2.0, emptyList(), null),
            SummaryItem(milk.name, milk.spec, "升", 1.25, listOf("食品", "生鲜", "乳制品"), milk.expiryAtEpochMillis)
        )
    }
    verify("empty inventory valid") { map(listOf(zero, negative, deleted)).items.isEmpty() }
    verify("zero capture valid") { mapInventorySummary(0, emptyList(), emptyList()).capturedAtEpochMillis == 0L }
    verify("upper capture valid") { mapInventorySummary(upper, emptyList(), emptyList()).capturedAtEpochMillis == upper }
    verify("rejects no valid positive decimal by rounding") {
        map(listOf(uncategorized.copy(quantity = 0.000001))).items.single().quantity == 0.000001
    }
    verify("one-level category") { map(listOf(milk.copy(categoryId = 1))).items.single().categoryPath == listOf("食品") }
    verify("two-level category") { map(listOf(milk.copy(categoryId = 2))).items.single().categoryPath == listOf("食品", "生鲜") }
    verify("negative expiry is copied exactly") {
        map(listOf(uncategorized.copy(expiryAtEpochMillis = -86_400_000))).items.single().expiryAtEpochMillis == -86_400_000L
    }
    for (boundary in listOf(-upper, upper)) {
        verify("expiry boundary $boundary") { map(listOf(milk.copy(expiryAtEpochMillis = boundary))).items.single().expiryAtEpochMillis == boundary }
    }
    rejects("negative capture", "Capture timestamp out of range") { mapInventorySummary(-1, emptyList(), emptyList()) }
    rejects("capture overflow", "Capture timestamp out of range") { mapInventorySummary(upper + 1, emptyList(), emptyList()) }
    for (outside in listOf(-upper - 1, upper + 1)) {
        rejects("expiry overflow $outside", "Expiry timestamp out of range") { map(listOf(milk.copy(expiryAtEpochMillis = outside))) }
    }
    for (nonFinite in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
        rejects("nonfinite $nonFinite", "Non-finite stock quantity") { map(listOf(milk.copy(quantity = nonFinite))) }
    }
    rejects("empty name", "Missing item name or unit") { map(listOf(milk.copy(name = ""))) }
    rejects("empty unit", "Missing item name or unit") { map(listOf(milk.copy(unit = ""))) }
    rejects("missing assigned category", "Category ancestry cannot be resolved") { map(listOf(milk.copy(categoryId = 999))) }
    rejects("missing parent", "Category ancestry cannot be resolved") { map(listOf(milk), tree.filterNot { it.id == 1L }) }
    rejects("duplicate category ID", "Duplicate category ID") { map(listOf(milk), tree + tree.first()) }
    rejects("empty category name", "Missing category name") {
        map(listOf(milk), tree.map { if (it.id == 1L) it.copy(name = "") else it })
    }
    rejects("self-cycle", "Category ancestry cycle") {
        map(listOf(milk), tree.map { if (it.id == 3L) it.copy(parentId = 3) else it })
    }
    rejects("three-node cycle", "Category ancestry cycle") {
        map(listOf(milk), tree.map { if (it.id == 1L) it.copy(parentId = 3) else it })
    }
    rejects("deeper than three", "Category ancestry exceeds three levels") {
        map(listOf(milk.copy(categoryId = 4)), tree + CategorySourceRow(4, "第四层", 3))
    }
    println("Inventory summary mapper: $checks synthetic checks passed.")
}
