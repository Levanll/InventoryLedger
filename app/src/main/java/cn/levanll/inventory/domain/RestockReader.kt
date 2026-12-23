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
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

internal const val RESTOCK_CONFIGURED_LIMIT = 500
internal const val RESTOCK_FIELD_BYTES = 4096
internal const val RESTOCK_TOTAL_TEXT_BYTES = 1024 * 1024

internal enum class RestockLevel { DEPLETED, BELOW, AT_THRESHOLD }

internal data class RestockNeed(
    val id: Long,
    val name: String,
    val spec: String,
    val unit: String,
    val quantityCents: Long,
    val thresholdCents: Long,
    val differenceCents: Long,
    val level: RestockLevel
)

internal sealed interface RestockObservation {
    /** Ordered point-in-time needs only, not a write authorization or order suggestion. */
    data class Ready(val needs: List<RestockNeed>) : RestockObservation
    data object TooManyConfigured : RestockObservation
    data object TooMuchText : RestockObservation
    /** Invalid storage type, precision, range, required text or bounded field. */
    data object Unsupported : RestockObservation
    data object ReadFailed : RestockObservation
}

/** No rounding: represent the observed integer/shortest decimal REAL value, not original input precision. */
internal fun restockIntegerCents(value: Long): Long? = restockDecimalCents(BigDecimal.valueOf(value))
internal fun restockRealCents(value: Double): Long? =
    if (value.isFinite()) restockDecimalCents(BigDecimal.valueOf(value)) else null

private fun restockDecimalCents(value: BigDecimal): Long? {
    if (value.signum() < 0) return null
    return try {
        value.setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact()
    } catch (_: ArithmeticException) {
        null
    }
}

/**
 * Internal read-only observation of already-open Room. No singleton, UI, writes,
 * logging, files, network, forecast, category traversal or unit conversion.
 * Room owns the transaction/executor; this is not lock-free.
 * Every candidate is validated before any successful complete result, including
 * configured rows currently above threshold. Exactly numeric zero disables a
 * threshold; nonnumeric/negative/unsupported configured values cannot disappear
 * as a misleading empty list. Cap counts configured-or-invalid rows, not needs.
 * SQLite projections bound returned text/numeric values before cursor access;
 * not a guarantee about SQLite's internal allocations or runtime scan length.
 */
internal class RestockReader(private val db: AppDatabase) {
    suspend fun observe(): RestockObservation {
        currentCoroutineContext().ensureActive()
        val result = try {
            if (!db.isOpen || nestedTransaction()) {
                RestockObservation.ReadFailed
            } else db.withTransaction {
                val sql = db.openHelper.readableDatabase
                if (!sql.inTransaction()) RestockObservation.ReadFailed else read(sql)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SQLiteException) {
            RestockObservation.ReadFailed
        } catch (_: IllegalStateException) {
            // Closed database/transaction state, no private exception details.
            RestockObservation.ReadFailed
        } catch (e: RuntimeException) {
            // Public API only since 33; avoid linking this exception type on minSdk 24.
            if (e.javaClass.name != "android.database.CursorWindowAllocationException") throw e
            RestockObservation.ReadFailed
        }
        currentCoroutineContext().ensureActive()
        return result
    }

    // Room 2.6.1: also reject inherited suspending transaction ownership
    // after a dispatcher switch. Re-review when Room changes.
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

    private suspend fun read(sql: SupportSQLiteDatabase): RestockObservation {
        // CAST(TEXT AS BLOB) must be UTF-8, not a different SQLite encoding.
        val knownSchema = sql.query("PRAGMA user_version").use { c ->
            c.moveToFirst() && c.getType(0) == Cursor.FIELD_TYPE_INTEGER &&
                c.getLong(0) == 4L && !c.moveToNext()
        }
        val utf8 = sql.query("PRAGMA encoding").use { c ->
            c.moveToFirst() && c.getString(0) == "UTF-8" && !c.moveToNext()
        }
        if (!knownSchema || !utf8) return RestockObservation.Unsupported
        return sql.query(
            """
            SELECT CASE WHEN typeof(id)='integer' THEN id END,
              CASE WHEN typeof(name)='text' AND length(CAST(name AS BLOB)) <= ? THEN CAST(name AS BLOB) END,
              CASE WHEN typeof(spec)='text' AND length(CAST(spec AS BLOB)) <= ? THEN CAST(spec AS BLOB) END,
              CASE WHEN typeof(unit)='text' AND length(CAST(unit AS BLOB)) <= ? THEN CAST(unit AS BLOB) END,
              CASE WHEN typeof(quantity) IN ('integer','real') THEN quantity END,
              CASE WHEN typeof(low_threshold) IN ('integer','real') THEN low_threshold END
            FROM item
            WHERE deleted_at IS NULL
              AND CASE WHEN typeof(low_threshold) IN ('integer','real') AND low_threshold=0 THEN 0 ELSE 1 END=1
            ORDER BY id ASC LIMIT ?
            """.trimIndent(),
            arrayOf(RESTOCK_FIELD_BYTES, RESTOCK_FIELD_BYTES, RESTOCK_FIELD_BYTES, RESTOCK_CONFIGURED_LIMIT + 1)
        ).use { c ->
            currentCoroutineContext().ensureActive()
            if (c.count > RESTOCK_CONFIGURED_LIMIT) return@use RestockObservation.TooManyConfigured
            val needs = mutableListOf<RestockNeed>()
            var totalBytes = 0
            var previousId = 0L
            var seen = 0
            while (c.moveToNext()) {
                currentCoroutineContext().ensureActive()
                if (++seen > RESTOCK_CONFIGURED_LIMIT) return@use RestockObservation.TooManyConfigured
                val id = if (c.getType(0) == Cursor.FIELD_TYPE_INTEGER) c.getLong(0) else 0L
                if (id <= previousId) return@use RestockObservation.Unsupported
                previousId = id
                val name = c.boundedText(1) ?: return@use RestockObservation.Unsupported
                val spec = c.boundedText(2) ?: return@use RestockObservation.Unsupported
                val unit = c.boundedText(3) ?: return@use RestockObservation.Unsupported
                if (name.text.isBlank() || unit.text.isBlank()) return@use RestockObservation.Unsupported
                totalBytes += name.bytes + spec.bytes + unit.bytes
                if (totalBytes > RESTOCK_TOTAL_TEXT_BYTES) return@use RestockObservation.TooMuchText
                val quantity = c.cents(4) ?: return@use RestockObservation.Unsupported
                val threshold = c.cents(5)?.takeIf { it > 0 } ?: return@use RestockObservation.Unsupported
                if (quantity <= threshold) {
                    // Both values are nonnegative checked Longs, so this subtraction cannot overflow.
                    needs += RestockNeed(id, name.text, spec.text, unit.text, quantity, threshold,
                        threshold - quantity,
                        when {
                            quantity == 0L -> RestockLevel.DEPLETED
                            quantity < threshold -> RestockLevel.BELOW
                            else -> RestockLevel.AT_THRESHOLD
                        })
                }
            }
            if (seen != c.count) return@use RestockObservation.ReadFailed
            RestockObservation.Ready(needs.toList())
        }
    }

    private data class BoundedText(val text: String, val bytes: Int)

    private fun Cursor.boundedText(index: Int): BoundedText? {
        if (getType(index) != Cursor.FIELD_TYPE_BLOB) return null
        val bytes = getBlob(index) ?: return null
        if (bytes.size > RESTOCK_FIELD_BYTES) return null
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

    private fun Cursor.cents(index: Int): Long? = when (getType(index)) {
        Cursor.FIELD_TYPE_INTEGER -> restockIntegerCents(getLong(index))
        Cursor.FIELD_TYPE_FLOAT -> restockRealCents(getDouble(index))
        else -> null
    }
}
