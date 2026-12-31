package cn.levanll.inventory.domain

import java.util.Collections

internal const val STOCKTAKE_LIMIT = 500
internal const val STOCKTAKE_FIELD_BYTES = 4096
internal const val STOCKTAKE_TOTAL_BYTES = 1024 * 1024

/** Point-in-time exact category; null ID is an observed uncategorized row, not All. */
internal data class StocktakeCategory(val id: Long?, val path: List<HierarchyPathSegment>)

internal data class StocktakeRow(
    val id: Long,
    val category: StocktakeCategory,
    val name: String,
    val spec: String,
    val unit: String,
    val quantityCents: Long,
    val createdAt: Long,
    val updatedAt: Long,
    /** Latest observed stock record ID, so ordinary correction/undo ABA is not
     * inferred unchanged merely because the quantity and timestamp match. */
    val lastRecordId: Long?
)

internal class StocktakeSnapshot private constructor(val rows: List<StocktakeRow>) {
    val categories: List<StocktakeCategory> =
        Collections.unmodifiableList(ArrayList(rows.map { it.category }.distinct()))

    companion object {
        /** Reader supplies validated bounded text and category paths. Own the
         * immutable container; no caller can mutate a published observation. */
        internal fun fromOrderedRows(input: List<StocktakeRow>): StocktakeSnapshot? {
            if (input.size > STOCKTAKE_LIMIT) return null
            val ids = HashSet<Long>()
            val categories = HashMap<Long?, StocktakeCategory>()
            val copy = ArrayList<StocktakeRow>(input.size)
            for (row in input) {
                val c = row.category
                if (row.id <= 0L || !ids.add(row.id) || row.quantityCents < 0L ||
                    row.name.isBlank() || row.unit.isBlank() ||
                    row.createdAt < 0L || row.updatedAt < 0L ||
                    (row.lastRecordId != null && row.lastRecordId <= 0L) ||
                    c.path.size > 3 || c.path.any { it.id <= 0L || it.name.isBlank() } ||
                    c.path.map { it.id }.distinct().size != c.path.size ||
                    (c.id == null) != c.path.isEmpty() || c.id != c.path.lastOrNull()?.id) return null
                val category = StocktakeCategory(c.id, Collections.unmodifiableList(ArrayList(c.path)))
                if (categories.containsKey(c.id) && categories[c.id] != category) return null
                categories[c.id] = category
                copy += row.copy(category = category)
            }
            return StocktakeSnapshot(Collections.unmodifiableList(copy))
        }
    }
}

internal sealed interface StocktakeObservation {
    data class Ready(val snapshot: StocktakeSnapshot) : StocktakeObservation
    data object TooMany : StocktakeObservation
    data object TooMuchText : StocktakeObservation
    data object Unsupported : StocktakeObservation
    data object ReadFailed : StocktakeObservation
}

internal sealed interface StocktakeSelection {
    data object All : StocktakeSelection
    data class Exact(val category: StocktakeCategory) : StocktakeSelection
}

internal sealed interface StocktakeState {
    class Idle : StocktakeState
    class Loading internal constructor(internal val prior: Ready?) : StocktakeState
    class Unavailable(val observation: StocktakeObservation) : StocktakeState
    class Ready internal constructor(
        val snapshot: StocktakeSnapshot,
        val selection: StocktakeSelection,
        reviewed: Set<Long>,
        val onlyUnchecked: Boolean = false
    ) : StocktakeState {
        val reviewed: Set<Long> = Collections.unmodifiableSet(HashSet(reviewed))
        val visibleRows: List<StocktakeRow> = Collections.unmodifiableList(ArrayList(
            snapshot.rows.filter { selection === StocktakeSelection.All ||
                (selection as? StocktakeSelection.Exact)?.category == it.category }
        ))
        /** Full selected category remains the denominator; display filtering
         * never changes the selected category or its reviewed IDs. */
        val displayedRows: List<StocktakeRow> = if (onlyUnchecked)
            Collections.unmodifiableList(ArrayList(visibleRows.filter { it.id !in this.reviewed }))
        else visibleRows
        val reviewedVisibleCount: Int get() = visibleRows.count { it.id in reviewed }
    }
}

/** Main-confined ephemeral checklist. An exact rendered state (not simply
 * equal values) admits a callback. Re-read after refresh; no stock effect,
 * persistence or proof of physical accuracy. No retained marks after failure. */
internal class StocktakeSession {
    var state: StocktakeState = StocktakeState.Idle()
        private set

    fun begin(expected: StocktakeState): StocktakeState.Loading? {
        if (state !== expected || expected is StocktakeState.Loading) return null
        return StocktakeState.Loading(expected as? StocktakeState.Ready).also { state = it }
    }

    fun finish(owner: StocktakeState.Loading, result: StocktakeObservation): Boolean {
        if (state !== owner) return false
        state = when (result) {
            is StocktakeObservation.Ready -> {
                val old = owner.prior
                val oldRows = old?.snapshot?.rows.orEmpty().associateBy { it.id }
                val oldReviewed = old?.reviewed.orEmpty()
                val retained = result.snapshot.rows.filter { row ->
                    row.id in oldReviewed && oldRows[row.id] == row
                }.mapTo(HashSet()) { it.id }
                val selected = (old?.selection as? StocktakeSelection.Exact)?.takeIf {
                    it.category in result.snapshot.categories
                } ?: StocktakeSelection.All
                StocktakeState.Ready(result.snapshot, selected, retained, old?.onlyUnchecked ?: false)
            }
            else -> StocktakeState.Unavailable(result)
        }
        return true
    }

    fun select(expected: StocktakeState.Ready, selection: StocktakeSelection): Boolean {
        if (state !== expected || (selection is StocktakeSelection.Exact &&
                selection.category !in expected.snapshot.categories)) return false
        state = StocktakeState.Ready(expected.snapshot, selection, expected.reviewed, expected.onlyUnchecked)
        return true
    }

    /** Explicit session-only presentation change, never a new stock read. */
    fun setOnlyUnchecked(expected: StocktakeState.Ready, onlyUnchecked: Boolean): Boolean {
        if (state !== expected || expected.onlyUnchecked == onlyUnchecked) return false
        state = StocktakeState.Ready(expected.snapshot, expected.selection, expected.reviewed, onlyUnchecked)
        return true
    }

    /** Row reference must belong to the exact current displayed list. A
     * reviewed row hidden by the filter cannot be toggled until shown again. */
    fun mark(expected: StocktakeState.Ready, row: StocktakeRow, reviewed: Boolean): Boolean {
        if (state !== expected || expected.displayedRows.none { it === row }) return false
        val ids = HashSet(expected.reviewed)
        if (reviewed) ids.add(row.id) else ids.remove(row.id)
        state = StocktakeState.Ready(expected.snapshot, expected.selection, ids, expected.onlyUnchecked)
        return true
    }

    fun reset() { state = StocktakeState.Idle() }
}

internal fun stocktakeQuantity(cents: Long): String {
    require(cents >= 0L)
    val whole = cents / 100L
    val remainder = (cents % 100L).toInt()
    return when {
        remainder == 0 -> whole.toString()
        remainder % 10 == 0 -> "$whole.${remainder / 10}"
        remainder < 10 -> "$whole.0$remainder"
        else -> "$whole.$remainder"
    }
}
