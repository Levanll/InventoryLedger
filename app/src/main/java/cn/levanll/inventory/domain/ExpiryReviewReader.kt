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

internal const val EXPIRY_REVIEW_CONFIGURED_LIMIT = 500
internal const val EXPIRY_REVIEW_FIELD_BYTES = 4096
internal const val EXPIRY_REVIEW_TOTAL_TEXT_BYTES = 1024 * 1024
internal const val EXPIRY_REVIEW_DAY_MS = 86_400_000L

internal enum class ExpiryReviewBand { EXPIRED, URGENT, SOON, OUTSIDE_WINDOW }

/**
 * Same fixed-24-hour whole-day semantics as ItemDao's current count and
 * ExpiryPresentation: expiry strictly before now is expired, equality is
 * not expired, and a future interval just under 8 whole days is still in
 * the <=7 whole-day window. A recorded date is not a food-safety guarantee.
 */
internal data class ExpiryReviewTiming(
    val expiryAtMillis: Long,
    val wholeDays: Long,
    val band: ExpiryReviewBand
)

/** Null is unsupported stored expiry data/arithmetic, never an empty review. */
internal fun expiryReviewTiming(
    productionDateMillis: Long,
    shelfLifeDays: Long,
    asOfMillis: Long
): ExpiryReviewTiming? {
    // Exact current inbound shelf-life limit, no inferred/default dates.
    if (shelfLifeDays !in 1L..36500L) return null
    val expiryAt: Long
    val interval: Long
    val expired: Boolean
    try {
        val lifetime = Math.multiplyExact(shelfLifeDays, EXPIRY_REVIEW_DAY_MS)
        expiryAt = Math.addExact(productionDateMillis, lifetime)
        expired = expiryAt < asOfMillis
        interval = if (expired) Math.subtractExact(asOfMillis, expiryAt)
            else Math.subtractExact(expiryAt, asOfMillis)
    } catch (_: ArithmeticException) {
        return null
    }
    val days = interval / EXPIRY_REVIEW_DAY_MS
    return ExpiryReviewTiming(expiryAt, days, when {
        expired -> ExpiryReviewBand.EXPIRED
        days <= 3L -> ExpiryReviewBand.URGENT
        days <= Constants.EXPIRING_SOON_DAYS.toLong() -> ExpiryReviewBand.SOON
        else -> ExpiryReviewBand.OUTSIDE_WINDOW
    })
}

internal data class ExpiryReviewEntry(
    val id: Long,
    val name: String,
    val spec: String,
    val unit: String,
    val quantityCents: Long,
    val timing: ExpiryReviewTiming
)

internal sealed interface ExpiryReviewObservation {
    /** Ordered local snapshot of entered expiry information, not a write authorization. */
    data class Ready(val asOfMillis: Long, val entries: List<ExpiryReviewEntry>) : ExpiryReviewObservation
    data object TooManyConfigured : ExpiryReviewObservation
    data object TooMuchText : ExpiryReviewObservation
    data object Unsupported : ExpiryReviewObservation
    data object ReadFailed : ExpiryReviewObservation
}

/**
 * Internal read-only expiry review. No singleton lookup, UI, writes, logging,
 * files, network, notifications, URI/note/barcode access or category traversal.
 * Room owns the transaction/executor; this is not lock-free.
 *
 * The configured-or-invalid candidate set, not just matching expiry rows, is
 * bounded. Only exact numeric zero quantity and exact INTEGER zero expiry
 * enable flag can remove an otherwise active row from this set. Every retained
 * candidate (even one outside the time window) must have supported types,
 * quantities, text and dates before a complete result can be reported.
 * Bounded SQL projections limit returned field size, not SQLite's internal
 * allocations or scan duration. The clock is captured once in the owned read.
 */
internal class ExpiryReviewReader(
    private val db: AppDatabase,
    private val now: () -> Long = System::currentTimeMillis
) {
    suspend fun observe(): ExpiryReviewObservation {
        currentCoroutineContext().ensureActive()
        val result = try {
            if (!db.isOpen || nestedTransaction()) {
                ExpiryReviewObservation.ReadFailed
            } else db.withTransaction {
                val sql = db.openHelper.readableDatabase
                if (!sql.inTransaction()) ExpiryReviewObservation.ReadFailed else read(sql, now())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SQLiteException) {
            ExpiryReviewObservation.ReadFailed
        } catch (_: IllegalStateException) {
            ExpiryReviewObservation.ReadFailed
        } catch (e: RuntimeException) {
            // Public API only since 33; avoid linking this exception on minSdk 24.
            if (e.javaClass.name != "android.database.CursorWindowAllocationException") throw e
            ExpiryReviewObservation.ReadFailed
        }
        currentCoroutineContext().ensureActive()
        return result
    }

    // Room 2.6.1: also reject inherited suspending transaction ownership after
    // a dispatcher switch. Re-review when Room changes.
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

    private suspend fun read(sql: SupportSQLiteDatabase, asOfMillis: Long): ExpiryReviewObservation {
        val knownSchema = sql.query("PRAGMA user_version").use { c ->
            c.moveToFirst() && c.getType(0) == Cursor.FIELD_TYPE_INTEGER &&
                c.getLong(0) == 4L && !c.moveToNext()
        }
        val utf8 = sql.query("PRAGMA encoding").use { c ->
            c.moveToFirst() && c.getString(0) == "UTF-8" && !c.moveToNext()
        }
        if (!knownSchema || !utf8) return ExpiryReviewObservation.Unsupported
        return sql.query(
            """
            SELECT CASE WHEN typeof(id)='integer' THEN id END,
              CASE WHEN typeof(name)='text' AND length(CAST(name AS BLOB)) <= ? THEN CAST(name AS BLOB) END,
              CASE WHEN typeof(spec)='text' AND length(CAST(spec AS BLOB)) <= ? THEN CAST(spec AS BLOB) END,
              CASE WHEN typeof(unit)='text' AND length(CAST(unit AS BLOB)) <= ? THEN CAST(unit AS BLOB) END,
              CASE WHEN typeof(quantity) IN ('integer','real') THEN quantity END,
              CASE WHEN typeof(expiry_enabled)='integer' THEN expiry_enabled END,
              CASE WHEN typeof(production_date)='integer' THEN production_date END,
              CASE WHEN typeof(shelf_life_days)='integer' THEN shelf_life_days END
            FROM item
            WHERE deleted_at IS NULL
              AND CASE WHEN typeof(expiry_enabled)='integer' AND expiry_enabled=0 THEN 0 ELSE 1 END=1
              AND CASE WHEN typeof(quantity) IN ('integer','real') AND quantity=0 THEN 0 ELSE 1 END=1
            ORDER BY id ASC LIMIT ?
            """.trimIndent(),
            arrayOf(EXPIRY_REVIEW_FIELD_BYTES, EXPIRY_REVIEW_FIELD_BYTES, EXPIRY_REVIEW_FIELD_BYTES,
                EXPIRY_REVIEW_CONFIGURED_LIMIT + 1)
        ).use { c ->
            currentCoroutineContext().ensureActive()
            if (c.count > EXPIRY_REVIEW_CONFIGURED_LIMIT) return@use ExpiryReviewObservation.TooManyConfigured
            val entries = mutableListOf<ExpiryReviewEntry>()
            var seen = 0
            var previousId = 0L
            var totalBytes = 0
            while (c.moveToNext()) {
                currentCoroutineContext().ensureActive()
                if (++seen > EXPIRY_REVIEW_CONFIGURED_LIMIT) return@use ExpiryReviewObservation.TooManyConfigured
                val id = c.integer(0) ?: return@use ExpiryReviewObservation.Unsupported
                if (id <= previousId) return@use ExpiryReviewObservation.Unsupported
                previousId = id
                val name = c.boundedText(1) ?: return@use ExpiryReviewObservation.Unsupported
                val spec = c.boundedText(2) ?: return@use ExpiryReviewObservation.Unsupported
                val unit = c.boundedText(3) ?: return@use ExpiryReviewObservation.Unsupported
                if (name.text.isBlank() || unit.text.isBlank()) return@use ExpiryReviewObservation.Unsupported
                totalBytes += name.bytes + spec.bytes + unit.bytes
                if (totalBytes > EXPIRY_REVIEW_TOTAL_TEXT_BYTES) return@use ExpiryReviewObservation.TooMuchText
                val quantity = c.cents(4)?.takeIf { it > 0L } ?: return@use ExpiryReviewObservation.Unsupported
                if (c.integer(5) != 1L) return@use ExpiryReviewObservation.Unsupported
                val production = c.integer(6) ?: return@use ExpiryReviewObservation.Unsupported
                val shelfLife = c.integer(7) ?: return@use ExpiryReviewObservation.Unsupported
                val timing = expiryReviewTiming(production, shelfLife, asOfMillis)
                    ?: return@use ExpiryReviewObservation.Unsupported
                if (timing.band != ExpiryReviewBand.OUTSIDE_WINDOW) {
                    entries += ExpiryReviewEntry(id, name.text, spec.text, unit.text, quantity, timing)
                }
            }
            if (seen != c.count) return@use ExpiryReviewObservation.ReadFailed
            ExpiryReviewObservation.Ready(asOfMillis,
                entries.sortedWith(compareBy<ExpiryReviewEntry> { it.timing.expiryAtMillis }.thenBy { it.id }))
        }
    }

    private fun Cursor.integer(index: Int): Long? =
        if (getType(index) == Cursor.FIELD_TYPE_INTEGER) getLong(index) else null

    private data class BoundedText(val text: String, val bytes: Int)

    private fun Cursor.boundedText(index: Int): BoundedText? {
        if (getType(index) != Cursor.FIELD_TYPE_BLOB) return null
        val bytes = getBlob(index) ?: return null
        if (bytes.size > EXPIRY_REVIEW_FIELD_BYTES) return null
        return try {
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            BoundedText(text, bytes.size)
        } catch (_: CharacterCodingException) {
            null
        }
    }

    // Use the existing exact decimal cents codec; no rounding, unit conversion,
    // or inference about original input precision.
    private fun Cursor.cents(index: Int): Long? = when (getType(index)) {
        Cursor.FIELD_TYPE_INTEGER -> restockIntegerCents(getLong(index))
        Cursor.FIELD_TYPE_FLOAT -> restockRealCents(getDouble(index))
        else -> null
    }
}
