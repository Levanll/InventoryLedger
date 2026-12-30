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

private class JournalUnsupported : RuntimeException()
private class JournalReadFailure : RuntimeException()

private fun unsupported(): Nothing = throw JournalUnsupported()
private fun readFailure(): Nothing = throw JournalReadFailure()

/** One explicitly requested, read-only observation of the current item and recent
 * stock records, in one new Room transaction. No history-wide validation, balance
 * reconstruction, note/batch read, barcode lookup or assertion of completeness.
 * Output/SQL projections are bounded, not SQLite internal work or memory.
 */
internal class ItemJournalReader(private val db: AppDatabase) {
    suspend fun observe(itemId: Long): ItemJournalObservation {
        currentCoroutineContext().ensureActive()
        if (itemId <= 0L) return ItemJournalObservation.InvalidTarget
        val result = try {
            if (!db.isOpen || nestedTransaction()) {
                ItemJournalObservation.ReadFailed
            } else db.withTransaction {
                val sql = db.openHelper.readableDatabase
                if (!sql.inTransaction()) ItemJournalObservation.ReadFailed else read(sql, itemId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: JournalUnsupported) {
            ItemJournalObservation.Unsupported
        } catch (_: JournalReadFailure) {
            ItemJournalObservation.ReadFailed
        } catch (_: SQLiteException) {
            ItemJournalObservation.ReadFailed
        } catch (_: IllegalStateException) {
            ItemJournalObservation.ReadFailed
        } catch (e: RuntimeException) {
            // The exception class became public in API 33; keep minSdk 24 linkage safe.
            if (e.javaClass.name != "android.database.CursorWindowAllocationException") throw e
            ItemJournalObservation.ReadFailed
        }
        currentCoroutineContext().ensureActive()
        return result
    }

    // Room 2.6.1: reject inherited suspending transaction ownership after a
    // dispatcher switch as well as a normal nested transaction.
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

    private sealed interface ItemRead {
        data class Active(val item: JournalCurrentItem) : ItemRead
        data object Missing : ItemRead
        data object Deleted : ItemRead
    }

    private suspend fun read(sql: SupportSQLiteDatabase, itemId: Long): ItemJournalObservation {
        val schema = sql.query("PRAGMA user_version").use { c ->
            c.moveToFirst() && c.getType(0) == Cursor.FIELD_TYPE_INTEGER &&
                c.getLong(0) == 4L && !c.moveToNext()
        }
        val utf8 = sql.query("PRAGMA encoding").use { c ->
            c.moveToFirst() && c.getType(0) == Cursor.FIELD_TYPE_STRING &&
                c.getString(0) == "UTF-8" && !c.moveToNext()
        }
        if (!schema || !utf8) return ItemJournalObservation.Unsupported
        currentCoroutineContext().ensureActive()
        return when (val selected = readItem(sql, itemId)) {
            ItemRead.Missing -> ItemJournalObservation.MissingItem
            ItemRead.Deleted -> ItemJournalObservation.DeletedItem
            is ItemRead.Active -> {
                val rows = readRecords(sql, itemId)
                val window = journalWindow(itemId, rows) ?: unsupported()
                currentCoroutineContext().ensureActive()
                ItemJournalObservation.Ready(selected.item, window)
            }
        }
    }

    private suspend fun readItem(sql: SupportSQLiteDatabase, itemId: Long): ItemRead = sql.query(
        """
        SELECT CASE WHEN typeof(id)='integer' THEN id END,
          deleted_at IS NOT NULL,
          CASE WHEN typeof(deleted_at)='integer' THEN deleted_at END,
          CASE WHEN deleted_at IS NULL AND typeof(name)='text' AND length(CAST(name AS BLOB)) <= ? THEN CAST(name AS BLOB) END,
          CASE WHEN deleted_at IS NULL AND typeof(spec)='text' AND length(CAST(spec AS BLOB)) <= ? THEN CAST(spec AS BLOB) END,
          CASE WHEN deleted_at IS NULL AND typeof(unit)='text' AND length(CAST(unit AS BLOB)) <= ? THEN CAST(unit AS BLOB) END,
          CASE WHEN deleted_at IS NULL AND typeof(quantity) IN ('integer','real') THEN quantity END,
          CASE WHEN deleted_at IS NULL THEN barcode IS NOT NULL END,
          CASE WHEN deleted_at IS NULL AND typeof(barcode)='text' AND length(CAST(barcode AS BLOB)) <= ? THEN CAST(barcode AS BLOB) END
        FROM item WHERE id=? LIMIT 2
        """.trimIndent(),
        arrayOf(ITEM_JOURNAL_IDENTITY_BYTES, ITEM_JOURNAL_IDENTITY_BYTES, ITEM_JOURNAL_UNIT_BYTES,
            ITEM_JOURNAL_BARCODE_BYTES, itemId)
    ).use { c ->
        currentCoroutineContext().ensureActive()
        if (c.columnCount != 9) readFailure()
        val count = c.count
        if (count == 0) {
            if (c.moveToFirst()) readFailure()
            return@use ItemRead.Missing
        }
        if (count != 1 || !c.moveToFirst()) readFailure()
        val id = c.integer(0)
        if (id != itemId || id <= 0) unsupported()
        val deleted = c.optionalInteger(2, 1)
        val result = if (deleted != null) {
            // Do not read identity fields or history of deleted items.
            if ((3..8).any { !c.isNull(it) }) unsupported()
            ItemRead.Deleted
        } else {
            val name = c.text(3, ITEM_JOURNAL_IDENTITY_BYTES)
            val spec = c.text(4, ITEM_JOURNAL_IDENTITY_BYTES)
            val unit = c.text(5, ITEM_JOURNAL_UNIT_BYTES)
            if (name.isBlank() || unit.isBlank()) unsupported()
            val quantity = c.number(6)
            val present = c.present(7)
            val barcode = when (c.getType(8)) {
                Cursor.FIELD_TYPE_NULL -> journalBarcodeObservation(present, null)
                Cursor.FIELD_TYPE_BLOB -> c.getBlob(8)?.let { journalBarcodeObservation(present, it) }
                    ?: JournalBarcode.Unavailable
                else -> JournalBarcode.Unavailable
            }
            ItemRead.Active(JournalCurrentItem(id, name, spec, unit, quantity, barcode))
        }
        if (c.moveToNext()) readFailure()
        currentCoroutineContext().ensureActive()
        result
    }

    private suspend fun readRecords(sql: SupportSQLiteDatabase, itemId: Long): List<JournalRow> = sql.query(
        """
        SELECT CASE WHEN typeof(id)='integer' THEN id END,
          CASE WHEN typeof(item_id)='integer' THEN item_id END,
          CASE WHEN typeof(created_at)='integer' THEN created_at END,
          CASE WHEN typeof(type)='text' AND length(CAST(type AS BLOB)) <= ? THEN CAST(type AS BLOB) END,
          CASE WHEN typeof(delta) IN ('integer','real') THEN delta END,
          CASE WHEN typeof(before_qty) IN ('integer','real') THEN before_qty END,
          CASE WHEN typeof(after_qty) IN ('integer','real') THEN after_qty END,
          reason IS NOT NULL,
          CASE WHEN typeof(reason)='text' AND length(CAST(reason AS BLOB)) <= ? THEN CAST(reason AS BLOB) END,
          reverted_by IS NOT NULL,
          CASE WHEN typeof(reverted_by)='integer' THEN reverted_by END
        FROM stock_record WHERE item_id=?
        ORDER BY created_at DESC, id DESC LIMIT ?
        """.trimIndent(),
        arrayOf(ITEM_JOURNAL_KIND_BYTES, ITEM_JOURNAL_REASON_BYTES, itemId, ITEM_JOURNAL_READ_LIMIT)
    ).use { c ->
        currentCoroutineContext().ensureActive()
        val count = c.count
        if (count !in 0..ITEM_JOURNAL_READ_LIMIT) readFailure()
        val rows = ArrayList<JournalRow>(count)
        while (c.moveToNext()) {
            currentCoroutineContext().ensureActive()
            if (rows.size >= count) readFailure()
            val id = c.integer(0)
            val observedItem = c.integer(1)
            if (id <= 0 || observedItem != itemId) unsupported()
            val reason = if (c.present(7)) c.text(8, ITEM_JOURNAL_REASON_BYTES) else {
                if (!c.isNull(8)) unsupported()
                null
            }
            val reference = c.optionalInteger(10, 9)
            if (reference != null && reference <= 0) unsupported()
            rows += JournalRow(
                id, observedItem, c.integer(2),
                journalKind(c.text(3, ITEM_JOURNAL_KIND_BYTES)), journalReason(reason),
                c.number(4), c.number(5), c.number(6), reference
            )
        }
        if (rows.size != count) readFailure()
        currentCoroutineContext().ensureActive()
        rows
    }

    private fun Cursor.integer(index: Int): Long =
        if (getType(index) == Cursor.FIELD_TYPE_INTEGER) getLong(index) else unsupported()

    private fun Cursor.present(index: Int): Boolean = when (integer(index)) {
        0L -> false
        1L -> true
        else -> unsupported()
    }

    private fun Cursor.optionalInteger(index: Int, flag: Int): Long? =
        if (present(flag)) integer(index) else {
            if (!isNull(index)) unsupported()
            null
        }

    private fun Cursor.text(index: Int, limit: Int): String {
        if (getType(index) != Cursor.FIELD_TYPE_BLOB) unsupported()
        val bytes = getBlob(index) ?: unsupported()
        return journalDecodedText(bytes, limit) ?: unsupported()
    }

    private fun Cursor.number(index: Int): JournalNumber = when (getType(index)) {
        Cursor.FIELD_TYPE_INTEGER -> JournalNumber.Integer(getLong(index))
        Cursor.FIELD_TYPE_FLOAT -> journalReal(getDouble(index)) ?: unsupported()
        else -> unsupported()
    }
}
