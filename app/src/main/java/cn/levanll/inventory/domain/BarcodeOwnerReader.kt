package cn.levanll.inventory.domain

import android.annotation.SuppressLint
import android.database.Cursor
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import cn.levanll.inventory.data.db.AppDatabase
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Internal observation only. Nothing here authorizes an append, create or transfer. */
internal sealed interface BarcodeOwnerObservation {
    data object InvalidInput : BarcodeOwnerObservation
    data object Ambiguous : BarcodeOwnerObservation // at least two active exact matches
    data object MalformedOwner : BarcodeOwnerObservation // one match, unusable projection
    data class SoleOwner(val item: BarcodeOwnerItem, val path: BarcodeCategoryPath) : BarcodeOwnerObservation
    data class NoOwner(val memo: BarcodeMemoHint) : BarcodeOwnerObservation
}

internal data class BarcodeOwnerItem(
    val id: Long, val name: String, val spec: String, val unit: String,
    val categoryId: Long?, val quantity: Double, val expiryEnabled: Boolean,
    val productionDate: Long?, val shelfLifeDays: Int?, val createdAt: Long
)

internal sealed interface BarcodeCategoryPath {
    data object None : BarcodeCategoryPath
    data class Resolved(val segments: List<String>) : BarcodeCategoryPath
    enum class Problem { MISSING, CYCLE, DEPTH, MALFORMED }
    data class Unavailable(val problem: Problem) : BarcodeCategoryPath
}

internal sealed interface BarcodeMemoHint {
    data object None : BarcodeMemoHint
    data object Malformed : BarcodeMemoHint
    data class Hint(
        val name: String, val brand: String?, val spec: String?,
        val categoryId: Long?, val path: BarcodeCategoryPath
    ) : BarcodeMemoHint
}

/**
 * Already-open v4 Room DB, point-in-time local observation. Uses Room's
 * transaction executor (not lock-free). No singleton, network, cache, writes,
 * logs, input trimming or Unicode normalization. Exact SQLite BINARY TEXT
 * equality only: historical whitespace aliases and non-TEXT codes are not
 * inferred. Cursor TEXT is Android-decoded; this is not a byte-level UTF-8
 * corruption verifier. SQL CASE bounds text projection and suppresses wrong
 * numeric storage types before Cursor materialization; this is not a heap
 * guarantee for SQLite internals. A no-owner result is not permission to create or attach.
 *
 * No result from a caller's uncommitted nested transaction. A previously
 * observed owner still requires fresh verification in any later write.
 */
internal class BarcodeOwnerReader(private val db: AppDatabase) {
    suspend fun observe(rawCode: String): BarcodeOwnerObservation {
        if (!validText(rawCode) || rawCode.isBlank()) return BarcodeOwnerObservation.InvalidInput
        check(db.isOpen) { "barcode_owner_db_not_open" }
        currentCoroutineContext().ensureActive()
        rejectNestedTransaction()
        val result = db.withTransaction {
            val sql = db.openHelper.readableDatabase
            check(sql.inTransaction()) { "barcode_owner_transaction_required" }
            val observation = observeInTransaction(sql, rawCode)
            currentCoroutineContext().ensureActive()
            observation
        }
        currentCoroutineContext().ensureActive()
        return result
    }

    // Room 2.6.1: also reject inherited suspending transaction ownership
    // even after a dispatcher switch. Re-review on Room upgrade.
    @SuppressLint("RestrictedApi")
    private fun rejectNestedTransaction() {
        check(!db.inTransaction()) { "barcode_owner_nested_transaction" }
        try {
            db.assertNotSuspendingTransaction()
        } catch (_: IllegalStateException) {
            throw IllegalStateException("barcode_owner_nested_transaction")
        }
    }

    private fun observeInTransaction(sql: SupportSQLiteDatabase, rawCode: String): BarcodeOwnerObservation {
        // Read only IDs first: even a malformed row counts toward ambiguity.
        // LIMIT 2 means "at least two", not a count of all matches.
        val ids = sql.query(
            "SELECT CASE WHEN typeof(id)='integer' THEN id END FROM item WHERE barcode COLLATE BINARY = ? AND deleted_at IS NULL ORDER BY id ASC LIMIT 2",
            arrayOf(rawCode)
        ).use { c ->
            buildList { while (c.moveToNext()) add(c.integer(0)) }
        }
        if (ids.size >= 2) return BarcodeOwnerObservation.Ambiguous
        if (ids.isEmpty()) return BarcodeOwnerObservation.NoOwner(memo(sql, rawCode))

        val ownerId = ids.single() ?: return BarcodeOwnerObservation.MalformedOwner
        val item = sql.query(
            """
            SELECT CASE WHEN typeof(id)='integer' THEN id END,
              CASE WHEN typeof(name)='text' AND length(CAST(name AS BLOB))<=4096 THEN name END,
              CASE WHEN typeof(spec)='text' AND length(CAST(spec AS BLOB))<=4096 THEN spec END,
              CASE WHEN typeof(unit)='text' AND length(CAST(unit AS BLOB))<=4096 THEN unit END,
              CASE WHEN typeof(category_id)='integer' THEN category_id END,
              CASE WHEN typeof(quantity) IN ('integer','real') THEN quantity END,
              CASE WHEN typeof(expiry_enabled)='integer' THEN expiry_enabled END,
              CASE WHEN typeof(production_date)='integer' THEN production_date END,
              CASE WHEN typeof(shelf_life_days)='integer' THEN shelf_life_days END,
              CASE WHEN typeof(created_at)='integer' THEN created_at END,
              category_id IS NOT NULL, production_date IS NOT NULL, shelf_life_days IS NOT NULL
            FROM item WHERE id=? AND barcode COLLATE BINARY=? AND deleted_at IS NULL
            """.trimIndent(), arrayOf(ownerId, rawCode)
        ).use { c ->
            if (!c.moveToFirst()) null else owner(c)
        } ?: return BarcodeOwnerObservation.MalformedOwner
        // Owner fields exclusively from this row; no memo read.
        return BarcodeOwnerObservation.SoleOwner(item, categoryPath(sql, item.categoryId))
    }

    private fun owner(c: Cursor): BarcodeOwnerItem? {
        val id = c.integer(0)?.takeIf { it > 0 } ?: return null
        val name = c.text(1)?.takeIf { it.isNotBlank() } ?: return null
        val spec = c.text(2) ?: return null
        val unit = c.text(3)?.takeIf { it.isNotBlank() } ?: return null
        val category = c.integer(4)
        if (c.getLong(10) != 0L && category == null) return null
        val quantity = when (c.getType(5)) {
            Cursor.FIELD_TYPE_INTEGER, Cursor.FIELD_TYPE_FLOAT -> c.getDouble(5).takeIf { it.isFinite() }
            else -> null
        } ?: return null
        // Negative quantities still represent active rows; the observation
        // does not validate stock arithmetic or authorize a sale.
        val enabled = c.integer(6)?.takeIf { it == 0L || it == 1L } ?: return null
        val production = c.integer(7)
        if (c.getLong(11) != 0L && production == null) return null
        val daysLong = c.integer(8)
        if (c.getLong(12) != 0L && daysLong == null) return null
        val days = daysLong?.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()
        if (daysLong != null && days == null) return null
        if (enabled == 1L && (production == null || days == null || days !in 1..36500)) return null
        if (enabled == 0L && (production != null || days != null)) return null
        val createdAt = c.integer(9) ?: return null
        return BarcodeOwnerItem(id, name, spec, unit, category, quantity, enabled == 1L, production, days, createdAt)
    }

    private fun memo(sql: SupportSQLiteDatabase, rawCode: String): BarcodeMemoHint {
        // Optional text must distinguish an oversized or wrong-typed value
        // from a genuine SQL NULL. Project no unbounded strings.
        return sql.query(
            """
            SELECT
              CASE WHEN typeof(name)='text' AND length(CAST(name AS BLOB))<=4096 THEN name END,
              CASE WHEN typeof(brand)='text' AND length(CAST(brand AS BLOB))<=4096 THEN brand END,
              CASE WHEN typeof(spec)='text' AND length(CAST(spec AS BLOB))<=4096 THEN spec END,
              brand IS NOT NULL, spec IS NOT NULL,
              CASE WHEN typeof(category_id)='integer' THEN category_id END, category_id IS NOT NULL
            FROM barcode_memo WHERE barcode COLLATE BINARY=? ORDER BY id ASC LIMIT 2
            """.trimIndent(), arrayOf(rawCode)
        ).use { c ->
            if (!c.moveToFirst()) return@use BarcodeMemoHint.None
            val name = c.text(0)?.takeIf { it.isNotBlank() } ?: return@use BarcodeMemoHint.Malformed
            val brand = c.text(1)
            val spec = c.text(2)
            if ((c.getLong(3) != 0L && brand == null) || (c.getLong(4) != 0L && spec == null)) {
                return@use BarcodeMemoHint.Malformed
            }
            val category = c.integer(5)
            if (c.getLong(6) != 0L && category == null) return@use BarcodeMemoHint.Malformed
            if (c.moveToNext()) return@use BarcodeMemoHint.Malformed
            BarcodeMemoHint.Hint(name, brand, spec, category, categoryPath(sql, category))
        }
    }

    private data class Segment(val name: String, val depth: Long, val parentId: Long?)

    private fun categoryPath(sql: SupportSQLiteDatabase, categoryId: Long?): BarcodeCategoryPath {
        if (categoryId == null) return BarcodeCategoryPath.None
        val seen = HashSet<Long>()
        val segments = ArrayList<Segment>(3)
        var next: Long? = categoryId
        while (next != null) {
            val id = next
            if (!seen.add(id)) return unavailable(BarcodeCategoryPath.Problem.CYCLE)
            if (segments.size == 3) return unavailable(BarcodeCategoryPath.Problem.DEPTH)
            if (id <= 0L) return unavailable(BarcodeCategoryPath.Problem.MALFORMED)
            val segment = sql.query(
                """
                SELECT CASE WHEN typeof(name)='text' AND length(CAST(name AS BLOB))<=4096 THEN name END,
                       CASE WHEN typeof(depth)='integer' THEN depth END,
                       CASE WHEN typeof(parent_id)='integer' THEN parent_id END,
                       parent_id IS NOT NULL FROM category WHERE id=?
                """.trimIndent(), arrayOf(id)
            ).use { c ->
                if (!c.moveToFirst()) return unavailable(BarcodeCategoryPath.Problem.MISSING)
                val name = c.text(0)?.takeIf { it.isNotBlank() }
                    ?: return unavailable(BarcodeCategoryPath.Problem.MALFORMED)
                val depth = c.integer(1) ?: return unavailable(BarcodeCategoryPath.Problem.MALFORMED)
                val parent = c.integer(2)
                if (c.getLong(3) != 0L && parent == null) return unavailable(BarcodeCategoryPath.Problem.MALFORMED)
                Segment(name, depth, parent)
            }
            segments.add(segment)
            next = segment.parentId
        }
        val rootFirst = segments.asReversed()
        if (rootFirst.withIndex().any { (i, node) -> node.depth != (i + 1L) }) {
            return unavailable(BarcodeCategoryPath.Problem.DEPTH)
        }
        return BarcodeCategoryPath.Resolved(rootFirst.map { it.name })
    }

    private fun unavailable(problem: BarcodeCategoryPath.Problem) = BarcodeCategoryPath.Unavailable(problem)

    private fun Cursor.integer(index: Int): Long? =
        if (getType(index) == Cursor.FIELD_TYPE_INTEGER) getLong(index) else null

    private fun Cursor.text(index: Int): String? =
        if (getType(index) == Cursor.FIELD_TYPE_STRING) getString(index).takeIf(::validText) else null

    private fun validText(value: String): Boolean {
        if (value.length > 4096 || '\u0000' in value) return false
        var i = 0
        while (i < value.length) {
            val c = value[i++]
            if (Character.isHighSurrogate(c)) {
                if (i == value.length || !Character.isLowSurrogate(value[i++])) return false
            } else if (Character.isLowSurrogate(c)) return false
        }
        return value.toByteArray(Charsets.UTF_8).size <= 4096
    }
}
