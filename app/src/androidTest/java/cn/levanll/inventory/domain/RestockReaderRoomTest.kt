package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.BarcodeMemoEntity
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.CategoryRuleEntity
import cn.levanll.inventory.data.entity.FormMemoEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Synthetic in-memory Room only, exact disposable Next debug API 34. */
class RestockReaderRoomTest {
    private val at = 1760000000000L
    private suspend fun withDb(test: suspend (AppDatabase) -> Unit) {
        val inst = InstrumentationRegistry.getInstrumentation()
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            inst.targetContext.packageName == "cn.levanll.inventory.next" &&
            (inst.targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = Room.inMemoryDatabaseBuilder(inst.targetContext, AppDatabase::class.java).build()
        try {
            db.openHelper.writableDatabase
            test(db)
        } finally { db.close() }
    }

    private fun item(name: String = "QA item", spec: String = "", unit: String = "件",
                     qty: Double = 10.0, threshold: Double = 1.0,
                     deletedAt: Long? = null, categoryId: Long? = null) =
        ItemEntity(name = name, spec = spec, unit = unit, quantity = qty, lowThreshold = threshold,
            categoryId = categoryId, createdAt = at, updatedAt = at, deletedAt = deletedAt)

    private suspend fun snapshot(db: AppDatabase) = RecoveryCapture(db).capture("synthetic-restock", at)
    private fun ready(result: RestockObservation) = (result as RestockObservation.Ready).needs

    @Test fun retainedZeroThresholdEqualityFractionsAndIndependentUnitsAreExact() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val ids = db.withTransaction {
                    val cat = db.categoryDao().insert(CategoryEntity(name = "QA cat", createdAt = at))
                    val below = db.itemDao().insert(item("QA Same", "same spec", "件", 1.25, 2.5, categoryId = cat))
                    val equal = db.itemDao().insert(item("QA Same", "same spec", "克", 2.5, 2.5))
                    val zero = db.itemDao().insert(item("QA empty", qty = 0.0, threshold = 0.01))
                    db.itemDao().insert(item("QA above", qty = 5.0, threshold = 2.0))
                    db.itemDao().insert(item("QA disabled", qty = 0.0, threshold = 0.0))
                    db.itemDao().insert(item("QA deleted", qty = 0.0, threshold = 5.0, deletedAt = at))
                    val huge = db.itemDao().insert(item("QA bounded huge", qty = 0.0, threshold = 9e16))
                    db.recordDao().insert(StockRecordEntity(itemId = below, type = "IN",
                        delta = 1.25, beforeQty = 0.0, afterQty = 1.25, createdAt = at))
                    db.categoryDao().insertRule(CategoryRuleEntity(token = "QA rule", categoryId = cat, updatedAt = at))
                    db.categoryDao().insertMemo(FormMemoEntity(key = "qa-restock", value = "untouched", updatedAt = at))
                    db.barcodeDao().insert(BarcodeMemoEntity(barcode = "QA-NOT-READ", name = "memo", categoryId = cat, updatedAt = at))
                    listOf(below, equal, zero, huge)
                }
                val before = snapshot(db)
                val reader = RestockReader(db)
                val expected = listOf(
                    RestockNeed(ids[0], "QA Same", "same spec", "件", 125, 250, 125, RestockLevel.BELOW),
                    RestockNeed(ids[1], "QA Same", "same spec", "克", 250, 250, 0, RestockLevel.AT_THRESHOLD),
                    RestockNeed(ids[2], "QA empty", "", "件", 0, 1, 1, RestockLevel.DEPLETED),
                    RestockNeed(ids[3], "QA bounded huge", "", "件", 0, 9000000000000000000L,
                        9000000000000000000L, RestockLevel.DEPLETED)
                )
                assertEquals(expected, ready(reader.observe()))
                assertEquals(expected, ready(reader.observe()))
                assertArrayEquals(before, snapshot(db))
            }
        }
    }

    @Test fun exactlyDisabledZeroAndDeletedRowsIgnoreMalformedUnusedFields() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val ids = db.withTransaction {
                    listOf(db.itemDao().insert(item("QA disabled", threshold = 0.0)),
                        db.itemDao().insert(item("QA deleted", deletedAt = at)))
                }
                val before = snapshot(db)
                val huge = ByteArray(8192) { 65.toByte() }
                db.withTransaction {
                    for (id in ids) db.openHelper.writableDatabase.execSQL(
                        "UPDATE item SET quantity=?, name=? WHERE id=?", arrayOf(huge, huge, id))
                }
                // The exact disabled threshold and archived row are excluded, not interpreted as stock.
                assertTrue(ready(RestockReader(db).observe()).isEmpty())
                db.withTransaction {
                    for ((index, id) in ids.withIndex()) {
                        val sql = db.openHelper.writableDatabase
                        sql.query("SELECT typeof(quantity), quantity=?, typeof(name), name=? FROM item WHERE id=?",
                            arrayOf(huge, huge, id)).use { c ->
                            assertTrue(c.moveToFirst())
                            assertEquals("blob", c.getString(0)); assertEquals(1L, c.getLong(1))
                            assertEquals("blob", c.getString(2)); assertEquals(1L, c.getLong(3))
                            assertFalse(c.moveToNext())
                        }
                        sql.execSQL("UPDATE item SET quantity=?, name=? WHERE id=?",
                            arrayOf(10.0, if (index == 0) "QA disabled" else "QA deleted", id))
                    }
                }
                assertArrayEquals(before, snapshot(db))
            }
        }
    }

    private data class Anomaly(val column: String, val payload: Any, val storage: String, val original: Any)

    @Test fun everyConfiguredCandidateIsValidatedEvenWhenAboveThreshold() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val ids = db.withTransaction {
                    listOf(db.itemDao().insert(item("QA first", qty = 0.0)),
                        db.itemDao().insert(item("QA above")))
                }
                val before = snapshot(db)
                val reader = RestockReader(db)
                assertEquals(listOf(ids[0]), ready(reader.observe()).map { it.id })
                val hugeText = "x".repeat(8192)
                val hugeBlob = ByteArray(8192) { 65.toByte() }
                val anomalies = listOf(
                    Anomaly("name", hugeText, "text", "QA above"),
                    Anomaly("name", " ", "text", "QA above"),
                    Anomaly("spec", hugeBlob, "blob", ""),
                    Anomaly("unit", "", "text", "件"),
                    Anomaly("quantity", -0.01, "real", 10.0),
                    Anomaly("quantity", 10.001, "real", 10.0), // above threshold but unsupported precision
                    Anomaly("quantity", 1e100, "real", 10.0), // above threshold but unsupported range
                    Anomaly("quantity", hugeText, "text", 10.0),
                    Anomaly("quantity", hugeBlob, "blob", 10.0),
                    Anomaly("low_threshold", -1.0, "real", 1.0),
                    Anomaly("low_threshold", 0.001, "real", 1.0),
                    Anomaly("low_threshold", 1e100, "real", 1.0),
                    Anomaly("low_threshold", hugeText, "text", 1.0),
                    Anomaly("low_threshold", hugeBlob, "blob", 1.0)
                )
                for (a in anomalies) {
                    // Column names are fixed synthetic fixture literals above, never external input.
                    val update = "UPDATE item SET ${a.column}=? WHERE id=?"
                    db.withTransaction {
                        db.openHelper.writableDatabase.execSQL(update, arrayOf(a.payload, ids[1]))
                    }
                    assertSame(RestockObservation.Unsupported, reader.observe())
                    db.withTransaction {
                        val sql = db.openHelper.writableDatabase
                        // Equality checked inside SQLite; no malformed field is projected or logged here.
                        sql.query("SELECT typeof(${a.column}), ${a.column}=? FROM item WHERE id=?",
                            arrayOf(a.payload, ids[1])).use { c ->
                            assertTrue(c.moveToFirst())
                            assertEquals(a.storage, c.getString(0)); assertEquals(1L, c.getLong(1))
                            assertFalse(c.moveToNext())
                        }
                        sql.execSQL(update, arrayOf(a.original, ids[1]))
                    }
                    // Restore only our deliberate anomaly, then verify all six tables/sequences.
                    assertArrayEquals(before, snapshot(db))
                }
            }
        }
    }

    @Test fun invalidUtf8AndFieldByteBoundaryAreNotSilentlyNormalized() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val boundary = "界".repeat(1365) + "a" // exact 4096 UTF-8 bytes
                val id = db.withTransaction { db.itemDao().insert(item("QA", spec = boundary, qty = 0.0)) }
                val before = snapshot(db)
                val reader = RestockReader(db)
                assertEquals(boundary, ready(reader.observe()).single().spec)
                assertArrayEquals(before, snapshot(db))
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE item SET spec=? WHERE id=?", arrayOf(boundary + "b", id))
                }
                assertSame(RestockObservation.Unsupported, reader.observe())
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.query("SELECT typeof(spec), length(CAST(spec AS BLOB)), spec=? FROM item WHERE id=?",
                        arrayOf(boundary + "b", id)).use { c ->
                        assertTrue(c.moveToFirst()); assertEquals("text", c.getString(0))
                        assertEquals(4097L, c.getLong(1)); assertEquals(1L, c.getLong(2))
                    }
                    sql.execSQL("UPDATE item SET spec=CAST(X'80' AS TEXT) WHERE id=?", arrayOf(id))
                }
                assertSame(RestockObservation.Unsupported, reader.observe())
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.query("SELECT typeof(spec), hex(CAST(spec AS BLOB)) FROM item WHERE id=?", arrayOf(id)).use { c ->
                        assertTrue(c.moveToFirst()); assertEquals("text", c.getString(0)); assertEquals("80", c.getString(1))
                    }
                    sql.execSQL("UPDATE item SET spec=? WHERE id=?", arrayOf(boundary, id))
                }
                assertArrayEquals(before, snapshot(db))
            }
        }
    }

    @Test fun totalTextBudgetIncludesAboveThresholdConfiguredRows() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                // Each name+spec+unit is 1+4092+3=4096 bytes; 256 rows exactly 1 MiB.
                db.withTransaction {
                    repeat(256) { db.itemDao().insert(item(name = "x", spec = "s".repeat(4092))) }
                }
                val reader = RestockReader(db)
                val boundary = snapshot(db)
                assertTrue(ready(reader.observe()).isEmpty())
                assertArrayEquals(boundary, snapshot(db))
                db.withTransaction { db.itemDao().insert(item(name = "extra")) }
                val above = snapshot(db)
                assertSame(RestockObservation.TooMuchText, reader.observe())
                assertArrayEquals(above, snapshot(db))
            }
        }
    }

    @Test fun capCountsConfiguredRowsNotOnlyNeedsAtExact500And501() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                val ids = db.withTransaction {
                    val first = db.itemDao().insert(item("QA first", qty = 0.0))
                    repeat(499) { db.itemDao().insert(item("QA above")) }
                    db.itemDao().insert(item("QA disabled", threshold = 0.0))
                    db.itemDao().insert(item("QA deleted", deletedAt = at))
                    listOf(first)
                }
                val reader = RestockReader(db)
                val boundary = snapshot(db)
                assertEquals(ids, ready(reader.observe()).map { it.id })
                assertArrayEquals(boundary, snapshot(db))
                db.withTransaction { db.itemDao().insert(item("QA 501st above")) }
                val above = snapshot(db)
                assertSame(RestockObservation.TooManyConfigured, reader.observe())
                assertArrayEquals(above, snapshot(db))
            }
        }
    }

    @Test fun waitingReaderSeesCompleteWriterCommitAndCancelledReaderDoesNotReturn() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val id = db.withTransaction { db.itemDao().insert(item("QA before", qty = 4.0, threshold = 1.0)) }
                coroutineScope {
                    val writerEntered = CompletableDeferred<Unit>()
                    val release = CompletableDeferred<Unit>()
                    val writer = async {
                        db.withTransaction {
                            val row = requireNotNull(db.itemDao().getById(id))
                            db.itemDao().update(row.copy(name = "QA after", quantity = 1.0))
                            writerEntered.complete(Unit)
                            release.await()
                            val changed = requireNotNull(db.itemDao().getById(id))
                            db.itemDao().update(changed.copy(lowThreshold = 2.0))
                        }
                    }
                    writerEntered.await()
                    val reader = async(start = CoroutineStart.UNDISPATCHED) { RestockReader(db).observe() }
                    val cancelled = async(start = CoroutineStart.UNDISPATCHED) { RestockReader(db).observe() }
                    try {
                        assertFalse(reader.isCompleted); assertFalse(cancelled.isCompleted)
                        cancelled.cancel()
                    } finally { release.complete(Unit) }
                    writer.await()
                    cancelled.cancelAndJoin()
                    assertTrue(cancelled.isCancelled)
                    val expected = RestockNeed(id, "QA after", "", "件", 100, 200, 100, RestockLevel.BELOW)
                    assertEquals(listOf(expected), ready(reader.await()))
                    val after = snapshot(db)
                    assertEquals(listOf(expected), ready(RestockReader(db).observe()))
                    assertArrayEquals(after, snapshot(db))
                }
            }
        }
    }

    private class RollbackFixture : RuntimeException()

    @Test fun nestedReadAcrossDispatcherRefusesUncommittedAndRollsBack() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val id = db.withTransaction { db.itemDao().insert(item("QA before", qty = 0.0)) }
                val before = snapshot(db)
                try {
                    db.withTransaction {
                        val row = requireNotNull(db.itemDao().getById(id))
                        db.itemDao().update(row.copy(name = "QA uncommitted"))
                        assertSame(RestockObservation.ReadFailed,
                            withContext(Dispatchers.Default) { RestockReader(db).observe() })
                        throw RollbackFixture()
                    }
                } catch (_: RollbackFixture) { }
                assertArrayEquals(before, snapshot(db))
                assertEquals("QA before", ready(RestockReader(db).observe()).single().name)
            }
        }
    }
}
