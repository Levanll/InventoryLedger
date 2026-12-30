package cn.levanll.inventory.domain

import android.annotation.SuppressLint
import android.database.Cursor
import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import cn.levanll.inventory.data.db.AppDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** One bounded explicit Room observation; reads only current active stock,
 * category path and last record ID. No raw notes/barcodes/images/history body,
 * writes, preference changes, logging, filesystem, network or restore.
 * Limits bound result projections, not SQLite's internal execution cost. */
internal class StocktakeReader(private val db: AppDatabase) {
    suspend fun observe(): StocktakeObservation {
        currentCoroutineContext().ensureActive()
        val result = try {
            if (!db.isOpen || nestedTransaction()) StocktakeObservation.ReadFailed
            else db.withTransaction {
                val sql = db.openHelper.readableDatabase
                if (!sql.inTransaction()) StocktakeObservation.ReadFailed else read(sql)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SQLiteException) {
            StocktakeObservation.ReadFailed
        } catch (_: IllegalStateException) {
            StocktakeObservation.ReadFailed
        } catch (e: RuntimeException) {
            if (e.javaClass.name != "android.database.CursorWindowAllocationException") throw e
            StocktakeObservation.ReadFailed
        }
        currentCoroutineContext().ensureActive()
        return result
    }

    @SuppressLint("RestrictedApi")
    private fun nestedTransaction(): Boolean {
        if (db.inTransaction()) return true
        return try {
            db.assertNotSuspendingTransaction()
            false
        } catch (e: CancellationException) {
            throw e
        } catch (_: IllegalStateException) {
            true
        }
    }

    private suspend fun read(sql: SupportSQLiteDatabase): StocktakeObservation {
        val graph = when (val result = CategoryHierarchyReader(db).readForStocktake(sql)) {
            is CategoryHierarchyObservation.Ready -> result.hierarchy
            CategoryHierarchyObservation.TooMany -> return StocktakeObservation.TooMany
            CategoryHierarchyObservation.TooMuchText -> return StocktakeObservation.TooMuchText
            CategoryHierarchyObservation.Unsupported -> return StocktakeObservation.Unsupported
            CategoryHierarchyObservation.ReadFailed -> return StocktakeObservation.ReadFailed
        }
        currentCoroutineContext().ensureActive()
        val byId = graph.rows.associate { it.category.id to StocktakeCategory(it.category.id, it.path) }
        val ranks = graph.rows.mapIndexed { index, row -> row.category.id to index }.toMap()
        val uncategorized = StocktakeCategory(null, emptyList())

        // Check 501st ID before requesting any text projection. This is a
        // global cap; no partial or silently truncated category checklist.
        val count = sql.query(
            "SELECT COUNT(*) FROM (SELECT id FROM item WHERE deleted_at IS NULL ORDER BY id LIMIT ?)",
            arrayOf(STOCKTAKE_LIMIT + 1)
        ).use { c ->
            if (!c.moveToFirst()) return@use null
            val n = c.integer(0)
            if (c.moveToNext()) null else n
        } ?: return StocktakeObservation.ReadFailed
        if (count !in 0L..(STOCKTAKE_LIMIT + 1).toLong()) return StocktakeObservation.ReadFailed
        if (count > STOCKTAKE_LIMIT) return StocktakeObservation.TooMany
        currentCoroutineContext().ensureActive()

        val rows = ArrayList<StocktakeRow>(count.toInt())
        var totalBytes = 0
        val status = sql.query(
            """
            SELECT CASE WHEN typeof(i.id)='integer' THEN i.id END,
              i.category_id IS NOT NULL,
              CASE WHEN typeof(i.category_id)='integer' THEN i.category_id END,
              CASE WHEN typeof(i.quantity) IN ('integer','real') THEN i.quantity END,
              CASE WHEN typeof(i.created_at)='integer' THEN i.created_at END,
              CASE WHEN typeof(i.updated_at)='integer' THEN i.updated_at END,
              (SELECT MAX(r.id) FROM stock_record r WHERE r.item_id=i.id),
              CASE WHEN typeof(i.name)='text' THEN length(CAST(i.name AS BLOB)) END,
              CASE WHEN typeof(i.name)='text' AND length(CAST(i.name AS BLOB)) <= ? THEN CAST(i.name AS BLOB) END,
              CASE WHEN typeof(i.spec)='text' THEN length(CAST(i.spec AS BLOB)) END,
              CASE WHEN typeof(i.spec)='text' AND length(CAST(i.spec AS BLOB)) <= ? THEN CAST(i.spec AS BLOB) END,
              CASE WHEN typeof(i.unit)='text' THEN length(CAST(i.unit AS BLOB)) END,
              CASE WHEN typeof(i.unit)='text' AND length(CAST(i.unit AS BLOB)) <= ? THEN CAST(i.unit AS BLOB) END
            FROM item i WHERE i.deleted_at IS NULL ORDER BY i.id LIMIT ?
            """.trimIndent(),
            arrayOf(STOCKTAKE_FIELD_BYTES, STOCKTAKE_FIELD_BYTES, STOCKTAKE_FIELD_BYTES, STOCKTAKE_LIMIT + 1)
        ).use { c ->
            if (c.columnCount != 13 || c.count.toLong() != count) return@use StocktakeObservation.ReadFailed
            var previousId = 0L
            while (c.moveToNext()) {
                currentCoroutineContext().ensureActive()
                if (rows.size >= count) return@use StocktakeObservation.ReadFailed
                val id = c.integer(0)?.takeIf { it > previousId }
                    ?: return@use StocktakeObservation.Unsupported
                previousId = id
                val category = when (c.integer(1)) {
                    0L -> if (c.isNull(2)) uncategorized else return@use StocktakeObservation.Unsupported
                    1L -> {
                        val categoryId = c.integer(2) ?: return@use StocktakeObservation.Unsupported
                        byId[categoryId] ?: return@use StocktakeObservation.Unsupported
                    }
                    else -> return@use StocktakeObservation.Unsupported
                }
                val quantity = when (c.getType(3)) {
                    Cursor.FIELD_TYPE_INTEGER -> restockIntegerCents(c.getLong(3))
                    Cursor.FIELD_TYPE_FLOAT -> restockRealCents(c.getDouble(3))
                    else -> null
                } ?: return@use StocktakeObservation.Unsupported
                val created = c.integer(4)?.takeIf { it >= 0L } ?: return@use StocktakeObservation.Unsupported
                val updated = c.integer(5)?.takeIf { it >= 0L } ?: return@use StocktakeObservation.Unsupported
                val record = if (c.isNull(6)) null else {
                    c.integer(6)?.takeIf { it > 0L } ?: return@use StocktakeObservation.Unsupported
                }
                val fields = ArrayList<String>(3)
                for (index in listOf(7, 9, 11)) {
                    val bytes = c.integer(index)?.takeIf { it >= 0L } ?: return@use StocktakeObservation.Unsupported
                    if (bytes > STOCKTAKE_FIELD_BYTES || bytes > STOCKTAKE_TOTAL_BYTES - totalBytes)
                        return@use StocktakeObservation.TooMuchText
                    if (c.getType(index + 1) != Cursor.FIELD_TYPE_BLOB) return@use StocktakeObservation.Unsupported
                    val raw = c.getBlob(index + 1) ?: return@use StocktakeObservation.Unsupported
                    if (raw.size.toLong() != bytes) return@use StocktakeObservation.Unsupported
                    val value = strictText(raw) ?: return@use StocktakeObservation.Unsupported
                    if (index != 9 && value.isBlank()) return@use StocktakeObservation.Unsupported
                    totalBytes += raw.size
                    fields += value
                }
                rows += StocktakeRow(id, category, fields[0], fields[1], fields[2],
                    quantity, created, updated, record)
            }
            if (rows.size.toLong() != count) return@use StocktakeObservation.ReadFailed
            val ordered = rows.sortedWith(compareBy<StocktakeRow> {
                it.category.id?.let { id -> ranks[id] } ?: Int.MAX_VALUE
            }.thenBy { it.name }.thenBy { it.spec }.thenBy { it.id })
            StocktakeSnapshot.fromOrderedRows(ordered)?.let { StocktakeObservation.Ready(it) }
                ?: StocktakeObservation.Unsupported
        }
        return status
    }

    private fun Cursor.integer(index: Int): Long? =
        if (getType(index) == Cursor.FIELD_TYPE_INTEGER) getLong(index) else null

    private fun strictText(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString().takeUnless { '\u0000' in it }
    } catch (_: CharacterCodingException) {
        null
    }
}
