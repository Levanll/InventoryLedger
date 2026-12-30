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

/**
 * Explicit read-only global review of retained removed item rows in one new
 * Room transaction. No singleton lookup, opening, writes, files, network,
 * stock quantities, notes, barcode/URI, category lookup or stock record join.
 * Only the observed bounded prefix is validated; no complete removal history,
 * full schema audit, or restoration promise. SQL bounds returned values, not
 * SQLite's internal work, sort cost or memory.
 */
internal class RemovedItemReader(private val db: AppDatabase) {
    suspend fun observe(): RemovedItemObservation {
        currentCoroutineContext().ensureActive()
        val result = try {
            if (!db.isOpen || nestedTransaction()) RemovedItemObservation.ReadFailed
            else db.withTransaction {
                val sql = db.openHelper.readableDatabase
                if (!sql.inTransaction()) RemovedItemObservation.ReadFailed else read(sql)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SQLiteException) {
            RemovedItemObservation.ReadFailed
        } catch (_: IllegalStateException) {
            RemovedItemObservation.ReadFailed
        } catch (e: RuntimeException) {
            // Public exception class only from API 33; remain minSdk 24 safe.
            if (e.javaClass.name != "android.database.CursorWindowAllocationException") throw e
            RemovedItemObservation.ReadFailed
        }
        currentCoroutineContext().ensureActive()
        return result
    }

    // Room 2.6.1: reject inherited suspending transaction ownership too.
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

    private suspend fun read(sql: SupportSQLiteDatabase): RemovedItemObservation {
        val schema = sql.query("PRAGMA main.user_version").use { c ->
            c.columnCount == 1 && c.moveToFirst() &&
                c.integer(0) == 4L && !c.moveToNext()
        }
        currentCoroutineContext().ensureActive()
        val utf8 = sql.query("PRAGMA main.encoding").use { c ->
            c.columnCount == 1 && c.moveToFirst() &&
                c.getType(0) == Cursor.FIELD_TYPE_STRING &&
                c.getString(0) == "UTF-8" && !c.moveToNext()
        }
        currentCoroutineContext().ensureActive()
        if (!schema || !utf8) return RemovedItemObservation.Unsupported

        // Only the exact ordinary physical main.item table is eligible, not
        // a view, virtual table or temp shadow. No full schema equivalence claim.
        val physicalItem = sql.query(
            "SELECT type,name,tbl_name,rootpage FROM main.sqlite_master WHERE name COLLATE BINARY='item' LIMIT 2"
        ).use { c ->
            c.columnCount == 4 && c.count == 1 && c.moveToFirst() &&
                c.exactText(0, "table") && c.exactText(1, "item") &&
                c.exactText(2, "item") && (c.integer(3)?.let { it > 0L } == true) &&
                !c.moveToNext()
        }
        currentCoroutineContext().ensureActive()
        if (!physicalItem) return RemovedItemObservation.Unsupported

        val observed = sql.query(
            """
            SELECT CASE WHEN typeof(id)='integer' THEN id END,
              CASE WHEN typeof(name)='text' AND length(CAST(name AS BLOB)) <= ? THEN CAST(name AS BLOB) END,
              CASE WHEN typeof(spec)='text' AND length(CAST(spec AS BLOB)) <= ? THEN CAST(spec AS BLOB) END,
              CASE WHEN typeof(deleted_at)='integer' THEN deleted_at END
            FROM main.item WHERE deleted_at IS NOT NULL
            ORDER BY deleted_at DESC, id DESC LIMIT 51
            """.trimIndent(),
            arrayOf(REMOVED_ITEM_FIELD_BYTES, REMOVED_ITEM_FIELD_BYTES)
        ).use { c ->
            currentCoroutineContext().ensureActive()
            if (c.columnCount != 4) return RemovedItemObservation.ReadFailed
            val count = c.count
            if (count !in 0..REMOVED_ITEM_READ_LIMIT) return RemovedItemObservation.ReadFailed
            val rows = ArrayList<ObservedRemovedItem>(count)
            var totalBytes = 0
            while (c.moveToNext()) {
                currentCoroutineContext().ensureActive()
                if (rows.size >= count) return RemovedItemObservation.ReadFailed
                val id = c.integer(0) ?: return RemovedItemObservation.Unsupported
                val name = c.boundedText(1) ?: return RemovedItemObservation.Unsupported
                val spec = c.boundedText(2) ?: return RemovedItemObservation.Unsupported
                val deletedAt = c.integer(3) ?: return RemovedItemObservation.Unsupported
                // Both fields have already been bounded before cursor projection.
                val size = name.size + spec.size
                if (size > REMOVED_ITEM_TOTAL_TEXT_BYTES - totalBytes)
                    return RemovedItemObservation.Unsupported
                totalBytes += size
                rows += ObservedRemovedItem(id, name, spec, deletedAt)
            }
            if (rows.size != count) return RemovedItemObservation.ReadFailed
            currentCoroutineContext().ensureActive()
            rows
        }
        val window = removedItemWindow(observed) ?: return RemovedItemObservation.Unsupported
        currentCoroutineContext().ensureActive()
        return RemovedItemObservation.Ready(window)
    }

    private fun Cursor.integer(index: Int): Long? =
        if (getType(index) == Cursor.FIELD_TYPE_INTEGER) getLong(index) else null

    private fun Cursor.exactText(index: Int, token: String): Boolean =
        getType(index) == Cursor.FIELD_TYPE_STRING && getString(index) == token

    private fun Cursor.boundedText(index: Int): ByteArray? =
        if (getType(index) != Cursor.FIELD_TYPE_BLOB) null
        else getBlob(index)?.takeIf { it.size <= REMOVED_ITEM_FIELD_BYTES }
}
