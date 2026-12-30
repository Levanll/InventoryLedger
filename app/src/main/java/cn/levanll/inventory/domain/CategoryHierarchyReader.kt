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
 * Explicit read-only observations. observe() reads only the category graph;
 * observeSelectedStock() validates that graph and reads existing active and
 * used-up item queries within the same Room transaction. No writes, recursive
 * SQL, migration, logging, files or network. Limits bound the category graph
 * and active prefix, not unpaged used-up rows or SQLite's internal work.
 */
internal class CategoryHierarchyReader(private val db: AppDatabase) {
    suspend fun observe(): CategoryHierarchyObservation {
        currentCoroutineContext().ensureActive()
        val result = try {
            if (!db.isOpen || nestedTransaction()) CategoryHierarchyObservation.ReadFailed
            else db.withTransaction {
                val sql = db.openHelper.readableDatabase
                if (!sql.inTransaction()) CategoryHierarchyObservation.ReadFailed else read(sql)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SQLiteException) {
            CategoryHierarchyObservation.ReadFailed
        } catch (_: IllegalStateException) {
            CategoryHierarchyObservation.ReadFailed
        } catch (e: RuntimeException) {
            // This public exception class requires API 33; avoid linking on minSdk 24.
            if (e.javaClass.name != "android.database.CursorWindowAllocationException") throw e
            CategoryHierarchyObservation.ReadFailed
        }
        currentCoroutineContext().ensureActive()
        return result
    }

    /**
     * New explicit hierarchy-only read. Legacy root/All searches still call
     * their existing service paths. The fresh graph and BOTH existing item
     * queries share this one Room transaction. No cached descendants or DML.
     */
    suspend fun observeSelectedStock(
        requested: HierarchyStockScope?,
        keyword: String,
        limit: Int
    ): HierarchyStockObservation {
        currentCoroutineContext().ensureActive()
        if (requested == null || !InventoryWindowLimits.valid(limit)) return HierarchyStockObservation.InvalidRequest
        val result = try {
            if (!db.isOpen || nestedTransaction()) HierarchyStockObservation.ReadFailed
            else db.withTransaction {
                val sql = db.openHelper.readableDatabase
                if (!sql.inTransaction()) HierarchyStockObservation.ReadFailed
                else readSelectedStock(sql, requested, keyword, limit)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SQLiteException) {
            HierarchyStockObservation.ReadFailed
        } catch (_: IllegalStateException) {
            HierarchyStockObservation.ReadFailed
        } catch (e: RuntimeException) {
            if (e.javaClass.name != "android.database.CursorWindowAllocationException") throw e
            HierarchyStockObservation.ReadFailed
        }
        currentCoroutineContext().ensureActive()
        return result
    }

    private suspend fun readSelectedStock(
        sql: SupportSQLiteDatabase,
        requested: HierarchyStockScope,
        keyword: String,
        limit: Int
    ): HierarchyStockObservation {
        val observed = read(sql)
        currentCoroutineContext().ensureActive()
        val graph = when (observed) {
            is CategoryHierarchyObservation.Ready -> observed.hierarchy
            CategoryHierarchyObservation.TooMany -> return HierarchyStockObservation.TooManyCategories
            CategoryHierarchyObservation.TooMuchText -> return HierarchyStockObservation.TooMuchCategoryText
            CategoryHierarchyObservation.Unsupported -> return HierarchyStockObservation.Unsupported
            CategoryHierarchyObservation.ReadFailed -> return HierarchyStockObservation.ReadFailed
        }
        val chosen = graph.select(requested.selectedId) as? HierarchySelection.Ready
            ?: return HierarchyStockObservation.SelectionUnavailable
        if (!requested.matches(chosen.selected)) return HierarchyStockObservation.SelectionUnavailable
        val descendants = chosen.descendantIds
        if (!validHierarchyDescendants(requested, descendants)) return HierarchyStockObservation.Unsupported
        val escaped = escapeStockSearchLiteral(keyword)
        val barcode = keyword.takeUnless { it.isBlank() }
        val now = System.currentTimeMillis()
        currentCoroutineContext().ensureActive()
        val dao = db.itemDao()
        val active = dao.search(escaped, barcode, 1, descendants, now, limit + 1, 0)
        currentCoroutineContext().ensureActive()
        val usedUp = dao.listUsedUp(escaped, barcode, 1, descendants, now)
        currentCoroutineContext().ensureActive()
        return hierarchyStockResult(requested, descendants, active, usedUp, limit, now)
            ?: HierarchyStockObservation.Unsupported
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

    /** Stocktake's caller owns the same new Room transaction for graph and rows. */
    internal suspend fun readForStocktake(sql: SupportSQLiteDatabase): CategoryHierarchyObservation =
        if (db.isOpen && sql.inTransaction()) read(sql) else CategoryHierarchyObservation.ReadFailed

    private suspend fun read(sql: SupportSQLiteDatabase): CategoryHierarchyObservation {
        val schema = sql.query("PRAGMA user_version").use { c ->
            c.moveToFirst() && c.integer(0) == 4L && !c.moveToNext()
        }
        val utf8 = sql.query("PRAGMA encoding").use { c ->
            c.moveToFirst() && c.getType(0) == Cursor.FIELD_TYPE_STRING &&
                c.getString(0) == "UTF-8" && !c.moveToNext()
        }
        if (!schema || !utf8) return CategoryHierarchyObservation.Unsupported
        currentCoroutineContext().ensureActive()

        // Bounded ID-only lookahead: do not project any category name from
        // an over-limit graph, including the 501st row. Both reads share one transaction.
        val count = sql.query(
            "SELECT COUNT(*) FROM (SELECT id FROM category ORDER BY id ASC LIMIT ?)",
            arrayOf(HIERARCHY_CATEGORY_READ_LIMIT)
        ).use { c ->
            if (!c.moveToFirst()) return@use null
            val n = c.integer(0)
            if (c.moveToNext()) null else n
        } ?: return CategoryHierarchyObservation.ReadFailed
        if (count !in 0L..HIERARCHY_CATEGORY_READ_LIMIT.toLong()) return CategoryHierarchyObservation.ReadFailed
        if (count > HIERARCHY_CATEGORY_LIMIT) return CategoryHierarchyObservation.TooMany
        currentCoroutineContext().ensureActive()

        return sql.query(
            """
            SELECT CASE WHEN typeof(id)='integer' THEN id END,
              parent_id IS NOT NULL,
              CASE WHEN typeof(parent_id)='integer' THEN parent_id END,
              CASE WHEN typeof(depth)='integer' THEN depth END,
              CASE WHEN typeof(sort)='integer' THEN sort END,
              CASE WHEN typeof(name)='text' THEN length(CAST(name AS BLOB)) END,
              CASE WHEN typeof(name)='text' AND length(CAST(name AS BLOB)) <= ? THEN CAST(name AS BLOB) END
            FROM category ORDER BY id ASC LIMIT ?
            """.trimIndent(),
            arrayOf(HIERARCHY_NAME_BYTES, HIERARCHY_CATEGORY_READ_LIMIT)
        ).use { c ->
            if (c.columnCount != 7 || c.count.toLong() != count) return@use CategoryHierarchyObservation.ReadFailed
            val observed = ArrayList<ObservedHierarchyCategory>(count.toInt())
            var previousId = 0L
            var totalBytes = 0
            while (c.moveToNext()) {
                currentCoroutineContext().ensureActive()
                if (observed.size >= count) return@use CategoryHierarchyObservation.ReadFailed
                val id = c.integer(0) ?: return@use CategoryHierarchyObservation.Unsupported
                if (id <= previousId) return@use CategoryHierarchyObservation.Unsupported
                previousId = id
                val parent = when (c.integer(1)) {
                    0L -> if (c.isNull(2)) null else return@use CategoryHierarchyObservation.Unsupported
                    1L -> c.integer(2) ?: return@use CategoryHierarchyObservation.Unsupported
                    else -> return@use CategoryHierarchyObservation.Unsupported
                }
                val depth = c.integer(3)?.takeIf { it in 1L..3L }?.toInt()
                    ?: return@use CategoryHierarchyObservation.Unsupported
                val sort = c.integer(4)?.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()
                    ?: return@use CategoryHierarchyObservation.Unsupported
                val bytes = c.integer(5)?.takeIf { it in 1L..HIERARCHY_NAME_BYTES.toLong() }?.toInt()
                    ?: return@use CategoryHierarchyObservation.Unsupported
                if (bytes > HIERARCHY_TOTAL_NAME_BYTES - totalBytes) return@use CategoryHierarchyObservation.TooMuchText
                if (c.getType(6) != Cursor.FIELD_TYPE_BLOB) return@use CategoryHierarchyObservation.Unsupported
                val raw = c.getBlob(6) ?: return@use CategoryHierarchyObservation.Unsupported
                if (raw.size != bytes) return@use CategoryHierarchyObservation.Unsupported
                val name = hierarchyDecodedName(raw) ?: return@use CategoryHierarchyObservation.Unsupported
                totalBytes += bytes
                observed += ObservedHierarchyCategory(id, parent, depth, sort, name)
            }
            if (observed.size.toLong() != count) return@use CategoryHierarchyObservation.ReadFailed
            currentCoroutineContext().ensureActive()
            CategoryHierarchy.fromObserved(observed)
        }
    }

    private fun Cursor.integer(index: Int): Long? =
        if (getType(index) == Cursor.FIELD_TYPE_INTEGER) getLong(index) else null
}
