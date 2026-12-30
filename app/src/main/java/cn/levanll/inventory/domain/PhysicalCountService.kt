package cn.levanll.inventory.domain

import android.annotation.SuppressLint
import android.database.Cursor
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.StockRecordEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

internal const val COUNT_MAX_CENTS = 99_999_900L
private const val HISTORY_LIMIT = 10_000

/** ASCII absolute count, not a relative step; no rounding or unit conversion. */
internal fun parsePhysicalCountCents(text: String): Long? {
    if (text.length > 32) return null
    val s = text.trim(' ')
    if (!Regex("[0-9]{1,6}([.,][0-9]{1,2})?").matches(s)) return null
    val parts = s.replace(',', '.').split('.')
    val whole = parts[0].toLong()
    val fraction = if (parts.size == 2) parts[1].padEnd(2, '0').toLong() else 0L
    return (whole * 100L + fraction).takeIf { it in 0L..COUNT_MAX_CENTS }
}

internal object PhysicalCountAudit {
    const val REASON = "COUNT"
    const val NOTE = "Physical count correction"
}

internal enum class CountRefusal {
    INVALID_COUNT, MISSING, ARCHIVED, MALFORMED, HISTORY_LIMIT, STALE,
    EXPIRY_INCREASE, CLOCK_BACKWARDS
}

internal sealed interface CountPreviewResult {
    data class Ready(val preview: CountPreview) : CountPreviewResult
    data class Refused(val reason: CountRefusal) : CountPreviewResult
}

internal sealed interface CountApplyResult {
    data class Saved(val recordId: Long, val beforeCents: Long, val afterCents: Long) : CountApplyResult
    data object NoChange : CountApplyResult
    data class Refused(val reason: CountRefusal) : CountApplyResult
}

/** Preserve SQLite numeric storage type and finite REAL bits in the expectation/digest. */
internal sealed interface CountNumeric {
    data class Integer(val value: Long) : CountNumeric
    data class Real(val bits: Long) : CountNumeric
}

internal data class CountItemSnapshot(
    val id: Long, val name: String, val spec: String, val unit: String,
    val quantityCents: Long, val quantityStorage: CountNumeric,
    val expiryEnabled: Boolean, val createdAt: Long, val updatedAt: Long,
    // Bounded raw identity of the displayed fields plus category/expiry/barcode.
    // No barcode, note or photo is exposed to the future count dialog.
    val metadataDigest: String,
    val categoryId: Long? = null, val expiryAt: Long? = null
)

internal data class CountLedgerSnapshot(
    val rowCount: Int, val maxId: Long, val latestCreatedAt: Long?, val digest: String
)

internal data class CountPreview(val item: CountItemSnapshot, val ledger: CountLedgerSnapshot)

private class CountRejected(val reason: CountRefusal) : RuntimeException()
private fun refuse(reason: CountRefusal): Nothing = throw CountRejected(reason)
private fun malformed(): Nothing = refuse(CountRefusal.MALFORMED)

/**
 * Internal domain only, no caller in product UI. On an already-open Room v4 DB.
 * Both preview and confirmation obtain a new Room transaction; all SQL uses
 * fixed, typed bounded projections, no note/photo or unbounded entity reads.
 * Existing append-only records, compensation and markReverted changes are
 * bound by a per-item ordered digest. Not a proof against an exact identical
 * external replacement, nor a heap guarantee for SQLite internals. No restore.
 */
internal class PhysicalCountService(
    private val db: AppDatabase,
    private val clockMillis: () -> Long = System::currentTimeMillis
) {
    suspend fun preview(itemId: Long): CountPreviewResult {
        if (itemId <= 0) return CountPreviewResult.Refused(CountRefusal.MISSING)
        enter()
        return try {
            val p = db.withTransaction {
                val sql = db.openHelper.readableDatabase
                check(sql.inTransaction())
                snapshot(sql, itemId).also { currentCoroutineContext().ensureActive() }
            }
            currentCoroutineContext().ensureActive()
            CountPreviewResult.Ready(p)
        } catch (rejected: CountRejected) {
            CountPreviewResult.Refused(rejected.reason)
        }
    }

    suspend fun confirm(expected: CountPreview, countedCents: Long): CountApplyResult {
        if (countedCents !in 0L..COUNT_MAX_CENTS) {
            return CountApplyResult.Refused(CountRefusal.INVALID_COUNT)
        }
        enter()
        // Catch refusal ONLY outside the transaction, including readback
        // failures, so no change/record can escape a rejected transaction.
        return try {
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                check(sql.inTransaction())
                val current = snapshot(sql, expected.item.id)
                if (current != expected) refuse(CountRefusal.STALE)
                val item = current.item
                val before = item.quantityCents
                if (countedCents == before) {
                    currentCoroutineContext().ensureActive()
                    return@withTransaction CountApplyResult.NoChange
                }
                // No new batch or expiry date can be inferred from an increase.
                if (item.expiryEnabled && countedCents > before) refuse(CountRefusal.EXPIRY_INCREASE)
                if (current.ledger.rowCount >= HISTORY_LIMIT) refuse(CountRefusal.HISTORY_LIMIT)
                val now = clockMillis()
                if (now < maxOf(item.createdAt, item.updatedAt, current.ledger.latestCreatedAt ?: 0L)) {
                    refuse(CountRefusal.CLOCK_BACKWARDS)
                }
                currentCoroutineContext().ensureActive()
                val qty = countedCents / 100.0
                val beforeQty = before / 100.0
                val delta = (countedCents - before) / 100.0
                check(db.itemDao().setPhysicalCountQuantity(
                    item.id, beforeQty, item.updatedAt, qty, now
                ) == 1) { "physical_count_update_not_one" }
                val recId = db.recordDao().insert(
                    StockRecordEntity(
                        itemId = item.id, type = RecType.ADJUST,
                        delta = delta, beforeQty = beforeQty, afterQty = qty,
                        batchId = null, reason = PhysicalCountAudit.REASON,
                        note = PhysicalCountAudit.NOTE, revertedBy = null, createdAt = now
                    )
                )
                check(recId > current.ledger.maxId && recId > 0L) { "physical_count_invalid_audit_id" }
                // Re-read quantity and identity unchanged apart from qty/time,
                // exact inserted audit and all preceding in-scope ledger rows.
                val after = readItem(sql, item.id)
                check(after.quantityCents == countedCents && after.updatedAt == now &&
                    after.copy(quantityCents = item.quantityCents, quantityStorage = item.quantityStorage,
                        updatedAt = item.updatedAt) == item) { "physical_count_item_readback" }
                checkAudit(sql, recId, item.id, before, countedCents, now)
                check(readLedger(sql, item.id, excludedId = recId) == current.ledger) {
                    "physical_count_prior_ledger_changed"
                }
                currentCoroutineContext().ensureActive()
                CountApplyResult.Saved(recId, before, countedCents)
            }
            // No post-commit cancellation check that would turn a known commit
            // into a fabricated no-write result. A cancelled caller must reread.
        } catch (rejected: CountRejected) {
            CountApplyResult.Refused(rejected.reason)
        }
    }

    @SuppressLint("RestrictedApi")
    private suspend fun enter() {
        check(db.isOpen) { "physical_count_db_not_open" }
        currentCoroutineContext().ensureActive()
        check(!db.inTransaction()) { "physical_count_nested_transaction" }
        // Pinned Room 2.6.1: also reject inherited suspending transaction
        // context after a dispatcher switch. Re-review on Room upgrade.
        try {
            db.assertNotSuspendingTransaction()
        } catch (_: IllegalStateException) {
            throw IllegalStateException("physical_count_nested_transaction")
        }
    }

    private suspend fun snapshot(sql: SupportSQLiteDatabase, id: Long): CountPreview =
        CountPreview(readItem(sql, id), readLedger(sql, id))

    private fun readItem(sql: SupportSQLiteDatabase, id: Long): CountItemSnapshot =
        sql.query(
            """
            SELECT CASE WHEN typeof(id)='integer' THEN id END,
              CASE WHEN typeof(name)='text' AND length(CAST(name AS BLOB))<=4096 THEN CAST(name AS BLOB) END,
              CASE WHEN typeof(spec)='text' AND length(CAST(spec AS BLOB))<=4096 THEN CAST(spec AS BLOB) END,
              CASE WHEN typeof(unit)='text' AND length(CAST(unit AS BLOB))<=128 THEN CAST(unit AS BLOB) END,
              CASE WHEN typeof(barcode)='text' AND length(CAST(barcode AS BLOB))<=4096 THEN CAST(barcode AS BLOB) END,
              CASE WHEN typeof(category_id)='integer' THEN category_id END,
              CASE WHEN typeof(quantity) IN ('integer','real') THEN quantity END,
              CASE WHEN typeof(expiry_enabled)='integer' THEN expiry_enabled END,
              CASE WHEN typeof(production_date)='integer' THEN production_date END,
              CASE WHEN typeof(shelf_life_days)='integer' THEN shelf_life_days END,
              CASE WHEN typeof(created_at)='integer' THEN created_at END,
              CASE WHEN typeof(updated_at)='integer' THEN updated_at END,
              CASE WHEN typeof(deleted_at)='integer' THEN deleted_at END,
              barcode IS NOT NULL, category_id IS NOT NULL, production_date IS NOT NULL,
              shelf_life_days IS NOT NULL, deleted_at IS NOT NULL
            FROM item WHERE id=? LIMIT 1
            """.trimIndent(), arrayOf(id)
        ).use { c ->
            if (!c.moveToFirst()) refuse(CountRefusal.MISSING)
            val rowId = c.integer(0).takeIf { it == id && it > 0 } ?: malformed()
            val name = c.textBytes(1, 4096)
            val spec = c.textBytes(2, 4096)
            val unit = c.textBytes(3, 128)
            if (name.decoded.isBlank() || unit.decoded.isBlank()) malformed()
            val barcode = c.optionalText(4, 13, 4096)
            val category = c.optionalInteger(5, 14)?.also { if (it <= 0L) malformed() }
            val quantity = c.numeric(6)
            val cents = quantity.cents(signed = false)
            val expiry = c.integer(7).takeIf { it == 0L || it == 1L } ?: malformed()
            val production = c.optionalInteger(8, 15)
            val days = c.optionalInteger(9, 16)
            if (expiry == 1L) {
                if (production == null || production < 0L || days == null || days !in 1L..36500L ||
                    production > Long.MAX_VALUE - days * 86_400_000L) malformed()
            } else if (production != null || days != null) malformed()
            val created = c.nonNegative(10)
            val updated = c.nonNegative(11)
            val deleted = c.optionalInteger(12, 17)
            if (deleted != null) {
                if (deleted < 0L) malformed()
                refuse(CountRefusal.ARCHIVED)
            }
            val digest = CountDigest("inventory-count-item-v1")
            digest.long(rowId)
            digest.text(name); digest.text(spec); digest.text(unit); digest.text(barcode)
            digest.optionalLong(category); digest.long(expiry)
            digest.optionalLong(production); digest.optionalLong(days); digest.long(created)
            CountItemSnapshot(rowId, name.decoded, spec.decoded, unit.decoded, cents, quantity,
                expiry == 1L, created, updated, digest.finish(), category,
                if (expiry == 1L) production!! + days!! * 86_400_000L else null)
        }

    // Existing Room v4 index (item_id, created_at), with INTEGER rowid as
    // tie-breaker. LIMIT cap+1, no COUNT(*) or unbounded collection/sort.
    // Re-review this index/plan when Room schema changes.
    private suspend fun readLedger(
        sql: SupportSQLiteDatabase, id: Long, excludedId: Long? = null
    ): CountLedgerSnapshot {
        val predicate = if (excludedId == null) "item_id=?" else "item_id=? AND id<>?"
        val args = if (excludedId == null) arrayOf(id) else arrayOf(id, excludedId)
        val digest = CountDigest("inventory-count-ledger-v1")
        var count = 0
        var maxId = 0L
        var latest: Long? = null
        sql.query(
            "SELECT $LEDGER_PROJECTION FROM stock_record INDEXED BY index_stock_record_item_id_created_at " +
                "WHERE $predicate ORDER BY created_at ASC, id ASC LIMIT 10001", args
        ).use { c ->
            while (c.moveToNext()) {
                if (count == HISTORY_LIMIT) refuse(CountRefusal.HISTORY_LIMIT)
                currentCoroutineContext().ensureActive()
                val row = ledgerRow(c, id)
                digest.row(row)
                count++
                maxId = maxOf(maxId, row.id)
                latest = maxOf(latest ?: row.createdAt, row.createdAt)
            }
        }
        digest.long(count.toLong()); digest.long(maxId); digest.optionalLong(latest)
        return CountLedgerSnapshot(count, maxId, latest, digest.finish())
    }

    private fun checkAudit(sql: SupportSQLiteDatabase, id: Long, itemId: Long, before: Long,
        after: Long, now: Long) {
        sql.query(
            "SELECT $LEDGER_PROJECTION, " +
                "CASE WHEN typeof(note)='text' AND length(CAST(note AS BLOB))<=128 THEN CAST(note AS BLOB) END " +
                "FROM stock_record WHERE id=? AND item_id=? LIMIT 1", arrayOf(id, itemId)
        ).use { c ->
            check(c.moveToFirst()) { "physical_count_audit_missing" }
            val row = ledgerRow(c, itemId)
            check(row.id == id && row.type.decoded == RecType.ADJUST &&
                row.reason?.decoded == PhysicalCountAudit.REASON &&
                row.batch == null && row.revertedBy == null && row.createdAt == now &&
                row.delta.cents(signed = true) == after - before &&
                row.before.cents(signed = false) == before && row.after.cents(signed = false) == after &&
                c.textBytes(13, 128).decoded == PhysicalCountAudit.NOTE) {
                "physical_count_audit_readback"
            }
        }
    }

    private data class LedgerRow(
        val id: Long, val itemId: Long, val type: RawText, val delta: CountNumeric,
        val before: CountNumeric, val after: CountNumeric, val batch: RawText?,
        val reason: RawText?, val revertedBy: Long?, val createdAt: Long
    )

    private fun ledgerRow(c: Cursor, itemId: Long): LedgerRow {
        val id = c.integer(0).takeIf { it > 0L } ?: malformed()
        val rowItem = c.integer(1).takeIf { it == itemId } ?: malformed()
        val type = c.textBytes(2, 32).also {
            if (it.decoded !in setOf(RecType.IN, RecType.OUT, RecType.ADJUST)) malformed()
        }
        val delta = c.numeric(3)
        val before = c.numeric(4)
        val after = c.numeric(5)
        val batch = c.optionalText(6, 10, 128)
        val reason = c.optionalText(7, 11, 64)
        val reverted = c.optionalInteger(8, 12)?.also { if (it <= 0L) malformed() }
        return LedgerRow(id, rowItem, type, delta, before, after, batch, reason, reverted, c.nonNegative(9))
    }

    private data class RawText(val bytes: ByteArray, val decoded: String)

    private fun Cursor.integer(i: Int): Long =
        if (getType(i) == Cursor.FIELD_TYPE_INTEGER) getLong(i) else malformed()

    private fun Cursor.nonNegative(i: Int): Long = integer(i).also { if (it < 0L) malformed() }

    private fun Cursor.present(i: Int): Boolean =
        when (integer(i)) { 0L -> false; 1L -> true; else -> malformed() }

    private fun Cursor.optionalInteger(i: Int, flag: Int): Long? =
        if (present(flag)) integer(i) else { if (!isNull(i)) malformed(); null }

    private fun Cursor.textBytes(i: Int, max: Int): RawText {
        if (getType(i) != Cursor.FIELD_TYPE_BLOB) malformed()
        val bytes = getBlob(i)
        if (bytes.size > max) malformed()
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) { malformed() }
        if ('\u0000' in text) malformed()
        return RawText(bytes, text)
    }

    private fun Cursor.optionalText(i: Int, flag: Int, max: Int): RawText? =
        if (present(flag)) textBytes(i, max) else { if (!isNull(i)) malformed(); null }

    private fun Cursor.numeric(i: Int): CountNumeric = when (getType(i)) {
        Cursor.FIELD_TYPE_INTEGER -> CountNumeric.Integer(getLong(i))
        Cursor.FIELD_TYPE_FLOAT -> getDouble(i).let {
            if (!it.isFinite()) malformed()
            CountNumeric.Real(it.toRawBits())
        }
        else -> malformed()
    }

    private fun CountNumeric.cents(signed: Boolean): Long {
        val decimal = when (this) {
            is CountNumeric.Integer -> BigDecimal.valueOf(value)
            is CountNumeric.Real -> BigDecimal.valueOf(Double.fromBits(bits))
        }
        val result = try { decimal.movePointRight(2).longValueExact() }
        catch (_: ArithmeticException) { malformed() }
        val min = if (signed) -COUNT_MAX_CENTS else 0L
        if (result !in min..COUNT_MAX_CENTS) malformed()
        return result
    }

    private class CountDigest(version: String) {
        private val md = MessageDigest.getInstance("SHA-256")
        private val bytes = ByteArray(8)
        init { md.update(version.toByteArray(Charsets.UTF_8)); md.update(0.toByte()) }
        fun long(value: Long) {
            for (i in 0..7) bytes[i] = (value ushr ((7 - i) * 8)).toByte()
            md.update(bytes)
        }
        fun optionalLong(value: Long?) {
            if (value == null) md.update(0.toByte()) else { md.update(1.toByte()); long(value) }
        }
        fun text(value: RawText?) {
            if (value == null) md.update(0.toByte()) else {
                md.update(1.toByte()); long(value.bytes.size.toLong()); md.update(value.bytes)
            }
        }
        fun number(value: CountNumeric) = when (value) {
            is CountNumeric.Integer -> { md.update(1.toByte()); long(value.value) }
            is CountNumeric.Real -> { md.update(2.toByte()); long(value.bits) }
        }
        fun row(r: LedgerRow) {
            md.update(3.toByte()); long(r.id); long(r.itemId); text(r.type)
            number(r.delta); number(r.before); number(r.after); text(r.batch); text(r.reason)
            optionalLong(r.revertedBy); long(r.createdAt)
        }
        fun finish(): String = md.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    }

    companion object {
        private const val LEDGER_PROJECTION = """
            CASE WHEN typeof(id)='integer' THEN id END,
            CASE WHEN typeof(item_id)='integer' THEN item_id END,
            CASE WHEN typeof(type)='text' AND length(CAST(type AS BLOB))<=32 THEN CAST(type AS BLOB) END,
            CASE WHEN typeof(delta) IN ('integer','real') THEN delta END,
            CASE WHEN typeof(before_qty) IN ('integer','real') THEN before_qty END,
            CASE WHEN typeof(after_qty) IN ('integer','real') THEN after_qty END,
            CASE WHEN typeof(batch_id)='text' AND length(CAST(batch_id AS BLOB))<=128 THEN CAST(batch_id AS BLOB) END,
            CASE WHEN typeof(reason)='text' AND length(CAST(reason AS BLOB))<=64 THEN CAST(reason AS BLOB) END,
            CASE WHEN typeof(reverted_by)='integer' THEN reverted_by END,
            CASE WHEN typeof(created_at)='integer' THEN created_at END,
            batch_id IS NOT NULL, reason IS NOT NULL, reverted_by IS NOT NULL
        """
    }
}
