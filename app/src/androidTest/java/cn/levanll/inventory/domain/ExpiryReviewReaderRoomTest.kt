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
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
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

/** Synthetic in-memory Room only, exact disposable Next debug API34. */
class ExpiryReviewReaderRoomTest {
    private val at = 1760000000000L
    private val day = EXPIRY_REVIEW_DAY_MS
    private fun newDb(): AppDatabase {
        val inst = InstrumentationRegistry.getInstrumentation()
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            inst.targetContext.packageName == "cn.levanll.inventory.next" &&
            (inst.targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        return Room.inMemoryDatabaseBuilder(inst.targetContext, AppDatabase::class.java).build()
    }

    private suspend fun withDb(test: suspend (AppDatabase) -> Unit) {
        val db = newDb()
        try {
            db.openHelper.writableDatabase
            test(db)
        } finally { if (db.isOpen) db.close() }
    }

    private fun item(name: String = "QA item", spec: String = "", unit: String = "件",
                     qty: Double = 1.25, delta: Long = 0L, enabled: Boolean = true,
                     production: Long? = at + delta - day, shelf: Int? = 1,
                     deletedAt: Long? = null, categoryId: Long? = null) =
        ItemEntity(name = name, spec = spec, unit = unit, quantity = qty, lowThreshold = 0.0,
            categoryId = categoryId, expiryEnabled = enabled, productionDate = production,
            shelfLifeDays = shelf, createdAt = at, updatedAt = at, deletedAt = deletedAt)

    private suspend fun snapshot(db: AppDatabase) = RecoveryCapture(db).capture("synthetic-expiry-review", at)
    private fun reader(db: AppDatabase) = ExpiryReviewReader(db) { at }
    private fun ready(result: ExpiryReviewObservation): List<ExpiryReviewEntry> {
        val report = result as ExpiryReviewObservation.Ready
        assertEquals(at, report.asOfMillis)
        return report.entries
    }

    @Test fun validWholeDayMembershipOrderEqualityAndAllSixTablesAreExact() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val ids = db.withTransaction {
                    val cat = db.categoryDao().insert(CategoryEntity(name = "QA category", createdAt = at))
                    val seven = db.itemDao().insert(item("QA seven", delta = 8 * day - 1))
                    val expired = db.itemDao().insert(item("QA same", "同规格", "克", delta = -1, categoryId = cat)
                        .copy(note = "QA NOT projected", imageUri = "content://synthetic/opaque", barcode = "QA-NOT-READ"))
                    val equal = db.itemDao().insert(item("QA equality", delta = 0))
                    db.itemDao().insert(item("QA exact eight", delta = 8 * day))
                    val four = db.itemDao().insert(item("QA four", delta = 4 * day))
                    val tie = db.itemDao().insert(item("QA same", "同规格", "件", delta = -1))
                    val old = db.itemDao().insert(item("QA old", delta = -day))
                    db.itemDao().insert(item("QA disabled", delta = -day, enabled = false))
                    db.itemDao().insert(item("QA zero", delta = -day, qty = 0.0))
                    db.itemDao().insert(item("QA deleted", delta = -day, deletedAt = at))
                    db.recordDao().insert(StockRecordEntity(itemId = expired, type = "IN", delta = 1.25,
                        beforeQty = 0.0, afterQty = 1.25, createdAt = at))
                    db.categoryDao().insertRule(CategoryRuleEntity(token = "QA rule", categoryId = cat, updatedAt = at))
                    db.categoryDao().insertMemo(FormMemoEntity(key = "QA expiry", value = "unchanged", updatedAt = at))
                    db.barcodeDao().insert(BarcodeMemoEntity(barcode = "QA-MEMO", name = "memo", categoryId = cat, updatedAt = at))
                    listOf(old, expired, tie, equal, four, seven)
                }
                val before = snapshot(db)
                val clock = AtomicInteger()
                val r = ExpiryReviewReader(db) { clock.incrementAndGet(); at }
                val outcomes = ready(r.observe())
                assertEquals(1, clock.get())
                assertEquals(ids, outcomes.map { it.id })
                assertEquals(listOf(ExpiryReviewBand.EXPIRED, ExpiryReviewBand.EXPIRED, ExpiryReviewBand.EXPIRED,
                    ExpiryReviewBand.URGENT, ExpiryReviewBand.SOON, ExpiryReviewBand.SOON), outcomes.map { it.timing.band })
                assertEquals(listOf(1L, 0L, 0L, 0L, 4L, 7L), outcomes.map { it.timing.wholeDays })
                assertEquals(listOf(at - day, at - 1, at - 1, at, at + 4 * day, at + 8 * day - 1),
                    outcomes.map { it.timing.expiryAtMillis })
                assertTrue(outcomes.all { it.quantityCents == 125L })
                assertEquals("QA same", outcomes[1].name)
                assertEquals("同规格", outcomes[1].spec)
                assertEquals("克", outcomes[1].unit)
                assertEquals("件", outcomes[2].unit)
                assertEquals(ids.size, db.itemDao().countExpiringSoon(at, Constants.EXPIRING_SOON_DAYS))
                assertEquals(ids.take(3).toSet(), db.itemDao().listExpired(at).map { it.id }.toSet())
                assertEquals(outcomes, ready(r.observe()))
                assertEquals(2, clock.get())
                assertArrayEquals(before, snapshot(db))
            }
        }
    }

    @Test fun exactlyDisabledZeroAndDeletedRowsIgnoreMalformedUnusedFields() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val ids = db.withTransaction {
                    listOf(db.itemDao().insert(item("QA disabled", enabled = false)),
                        db.itemDao().insert(item("QA zero", qty = 0.0)),
                        db.itemDao().insert(item("QA deleted", deletedAt = at)))
                }
                val before = snapshot(db)
                val bad = ByteArray(8192) { 65.toByte() }
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.execSQL("UPDATE item SET quantity=?, name=? WHERE id=?", arrayOf(bad, bad, ids[0]))
                    sql.execSQL("UPDATE item SET expiry_enabled=?, production_date=? WHERE id=?", arrayOf(bad, bad, ids[1]))
                    sql.execSQL("UPDATE item SET quantity=?, expiry_enabled=? WHERE id=?", arrayOf(bad, bad, ids[2]))
                }
                assertTrue(ready(reader(db).observe()).isEmpty())
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    val columns = listOf("quantity" to "name", "expiry_enabled" to "production_date",
                        "quantity" to "expiry_enabled")
                    for (index in ids.indices) {
                        val (first, second) = columns[index]
                        // Names are fixed fixture literals above.
                        sql.query("SELECT typeof($first), $first=?, typeof($second), $second=? FROM item WHERE id=?",
                            arrayOf(bad, bad, ids[index])).use { c ->
                            assertTrue(c.moveToFirst())
                            assertEquals("blob", c.getString(0)); assertEquals(1L, c.getLong(1))
                            assertEquals("blob", c.getString(2)); assertEquals(1L, c.getLong(3))
                            assertFalse(c.moveToNext())
                        }
                    }
                    sql.execSQL("UPDATE item SET quantity=?, name=? WHERE id=?", arrayOf(1.25, "QA disabled", ids[0]))
                    sql.execSQL("UPDATE item SET expiry_enabled=?, production_date=? WHERE id=?", arrayOf(1L, at - day, ids[1]))
                    sql.execSQL("UPDATE item SET quantity=?, expiry_enabled=? WHERE id=?", arrayOf(1.25, 1L, ids[2]))
                }
                assertArrayEquals(before, snapshot(db))
            }
        }
    }

    private data class Anomaly(val column: String, val payload: Any?, val storage: String, val original: Any?)

    @Test fun everyInvalidConfiguredCandidateIncludingFutureRefusesPartialResult() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                val future = at + 20 * day - day
                val ids = db.withTransaction {
                    listOf(db.itemDao().insert(item("QA first", delta = -1)),
                        db.itemDao().insert(item("QA future", delta = 20 * day)))
                }
                val before = snapshot(db)
                val r = reader(db)
                assertEquals(listOf(ids[0]), ready(r.observe()).map { it.id })
                val bad = ByteArray(8192) { 65.toByte() }
                val anomalies = listOf(
                    Anomaly("name", " ", "text", "QA future"),
                    Anomaly("name", "x".repeat(4097), "text", "QA future"),
                    Anomaly("spec", bad, "blob", ""),
                    Anomaly("unit", "", "text", "件"),
                    Anomaly("quantity", -0.01, "real", 1.25),
                    Anomaly("quantity", 1.251, "real", 1.25),
                    Anomaly("quantity", 1e100, "real", 1.25),
                    Anomaly("quantity", "bad", "text", 1.25),
                    Anomaly("quantity", bad, "blob", 1.25),
                    Anomaly("expiry_enabled", 2L, "integer", 1L),
                    Anomaly("expiry_enabled", 1.5, "real", 1L),
                    Anomaly("expiry_enabled", "bad", "text", 1L),
                    Anomaly("expiry_enabled", bad, "blob", 1L),
                    Anomaly("production_date", null, "null", future),
                    Anomaly("production_date", 1.5, "real", future),
                    Anomaly("production_date", "bad", "text", future),
                    Anomaly("production_date", bad, "blob", future),
                    Anomaly("shelf_life_days", null, "null", 1L),
                    Anomaly("shelf_life_days", 0L, "integer", 1L),
                    Anomaly("shelf_life_days", 36501L, "integer", 1L),
                    Anomaly("shelf_life_days", 1.5, "real", 1L),
                    Anomaly("shelf_life_days", "bad", "text", 1L),
                    Anomaly("shelf_life_days", bad, "blob", 1L)
                )
                for (a in anomalies) {
                    // Column names are fixed fixture literals, never external input.
                    val update = "UPDATE item SET ${a.column}=? WHERE id=?"
                    db.withTransaction { db.openHelper.writableDatabase.execSQL(update, arrayOf(a.payload, ids[1])) }
                    assertSame(ExpiryReviewObservation.Unsupported, r.observe())
                    db.withTransaction {
                        val sql = db.openHelper.writableDatabase
                        sql.query("SELECT typeof(${a.column}), ${a.column} IS ? FROM item WHERE id=?",
                            arrayOf(a.payload, ids[1])).use { c ->
                            assertTrue(c.moveToFirst())
                            assertEquals(a.storage, c.getString(0)); assertEquals(1L, c.getLong(1))
                            assertFalse(c.moveToNext())
                        }
                        sql.execSQL(update, arrayOf(a.original, ids[1]))
                    }
                    assertArrayEquals(before, snapshot(db))
                }
            }
        }
    }

    @Test fun invalidUtf8AndExactFieldByteBoundaryAreNotSilentlyNormalized() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val boundary = "界".repeat(1365) + "a"
                val id = db.withTransaction { db.itemDao().insert(item("QA", spec = boundary)) }
                val before = snapshot(db)
                val r = reader(db)
                assertEquals(boundary, ready(r.observe()).single().spec)
                assertArrayEquals(before, snapshot(db))
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE item SET spec=? WHERE id=?", arrayOf(boundary + "b", id))
                }
                assertSame(ExpiryReviewObservation.Unsupported, r.observe())
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.query("SELECT typeof(spec), length(CAST(spec AS BLOB)), spec=? FROM item WHERE id=?",
                        arrayOf(boundary + "b", id)).use { c ->
                        assertTrue(c.moveToFirst()); assertEquals("text", c.getString(0))
                        assertEquals(4097L, c.getLong(1)); assertEquals(1L, c.getLong(2))
                        assertFalse(c.moveToNext())
                    }
                    sql.execSQL("UPDATE item SET spec=CAST(X'80' AS TEXT) WHERE id=?", arrayOf(id))
                }
                assertSame(ExpiryReviewObservation.Unsupported, r.observe())
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.query("SELECT typeof(spec), hex(CAST(spec AS BLOB)) FROM item WHERE id=?", arrayOf(id)).use { c ->
                        assertTrue(c.moveToFirst()); assertEquals("text", c.getString(0)); assertEquals("80", c.getString(1))
                        assertFalse(c.moveToNext())
                    }
                    sql.execSQL("UPDATE item SET spec=? WHERE id=?", arrayOf(boundary, id))
                }
                assertArrayEquals(before, snapshot(db))
            }
        }
    }

    @Test fun totalTextBudgetIncludesAllOutsideWindowCandidates() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                // 1 + 4092 + 3 = 4096 UTF-8 bytes per row; 256 rows exactly 1 MiB.
                db.withTransaction { repeat(256) {
                    db.itemDao().insert(item(name = "x", spec = "s".repeat(4092), delta = 20 * day))
                } }
                val r = reader(db)
                val boundary = snapshot(db)
                assertTrue(ready(r.observe()).isEmpty())
                assertArrayEquals(boundary, snapshot(db))
                db.withTransaction { db.itemDao().insert(item("extra", delta = 20 * day)) }
                val above = snapshot(db)
                assertSame(ExpiryReviewObservation.TooMuchText, r.observe())
                assertArrayEquals(above, snapshot(db))
            }
        }
    }

    @Test fun capCountsConfiguredCandidatesAtExact500And501NotOnlyDueRows() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                val id = db.withTransaction {
                    val first = db.itemDao().insert(item("QA due", delta = -1))
                    repeat(499) { db.itemDao().insert(item("QA future", delta = 20 * day)) }
                    db.itemDao().insert(item("QA disabled", enabled = false))
                    db.itemDao().insert(item("QA zero", qty = 0.0))
                    db.itemDao().insert(item("QA deleted", deletedAt = at))
                    first
                }
                val r = reader(db)
                val boundary = snapshot(db)
                assertEquals(listOf(id), ready(r.observe()).map { it.id })
                assertArrayEquals(boundary, snapshot(db))
                db.withTransaction { db.itemDao().insert(item("QA 501st future", delta = 20 * day)) }
                val above = snapshot(db)
                assertSame(ExpiryReviewObservation.TooManyConfigured, r.observe())
                assertArrayEquals(above, snapshot(db))
            }
        }
    }

    @Test fun actualStoredDateArithmeticOverflowFailsClosedAndExtremeEqualityIsValid() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val id = db.withTransaction { db.itemDao().insert(item("QA extreme", production = Long.MAX_VALUE - day + 1)) }
                var before = snapshot(db)
                assertSame(ExpiryReviewObservation.Unsupported, reader(db).observe())
                assertArrayEquals(before, snapshot(db))
                suspend fun change(production: Long) {
                    db.withTransaction {
                        val row = requireNotNull(db.itemDao().getById(id))
                        db.itemDao().update(row.copy(productionDate = production))
                    }
                }
                change(Long.MAX_VALUE - day)
                before = snapshot(db)
                assertSame(ExpiryReviewObservation.Unsupported, ExpiryReviewReader(db) { -1L }.observe())
                assertArrayEquals(before, snapshot(db))
                val equal = ExpiryReviewReader(db) { Long.MAX_VALUE }.observe() as ExpiryReviewObservation.Ready
                assertEquals(Long.MAX_VALUE, equal.asOfMillis)
                assertEquals(ExpiryReviewTiming(Long.MAX_VALUE, 0L, ExpiryReviewBand.URGENT), equal.entries.single().timing)
                assertArrayEquals(before, snapshot(db))
                change(Long.MIN_VALUE)
                before = snapshot(db)
                assertSame(ExpiryReviewObservation.Unsupported, ExpiryReviewReader(db) { Long.MAX_VALUE }.observe())
                assertArrayEquals(before, snapshot(db))
                val min = ExpiryReviewReader(db) { Long.MIN_VALUE }.observe() as ExpiryReviewObservation.Ready
                assertEquals(Long.MIN_VALUE, min.asOfMillis)
                assertEquals(ExpiryReviewTiming(Long.MIN_VALUE + day, 1L, ExpiryReviewBand.URGENT), min.entries.single().timing)
                assertArrayEquals(before, snapshot(db))
            }
        }
    }

    @Test fun waitingReaderSeesOnlyCompleteWriterCommitAndCancelledReaderDoesNotReturn() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val id = db.withTransaction { db.itemDao().insert(item("QA before", qty = 4.0, delta = 20 * day)) }
                val before = RecoverySnapshotDecoderV1.decode(snapshot(db))
                coroutineScope {
                    val writerEntered = CompletableDeferred<Unit>()
                    val release = CompletableDeferred<Unit>()
                    val readClock = AtomicInteger()
                    val cancelledClock = AtomicInteger()
                    val writer = async {
                        db.withTransaction {
                            val row = requireNotNull(db.itemDao().getById(id))
                            db.itemDao().update(row.copy(name = "QA after", quantity = 1.25))
                            writerEntered.complete(Unit)
                            withTimeout(10_000) { release.await() }
                            val changed = requireNotNull(db.itemDao().getById(id))
                            db.itemDao().update(changed.copy(productionDate = at - day - 1))
                        }
                    }
                    withTimeout(10_000) { writerEntered.await() }
                    val active = async(start = CoroutineStart.UNDISPATCHED) {
                        ExpiryReviewReader(db) { readClock.incrementAndGet(); at }.observe()
                    }
                    val cancelled = async(start = CoroutineStart.UNDISPATCHED) {
                        ExpiryReviewReader(db) { cancelledClock.incrementAndGet(); at }.observe()
                    }
                    try {
                        assertFalse(active.isCompleted); assertFalse(cancelled.isCompleted)
                        assertEquals(0, readClock.get()); assertEquals(0, cancelledClock.get())
                        cancelled.cancel()
                    } finally { assertTrue(release.complete(Unit)) }
                    writer.await()
                    cancelled.cancelAndJoin()
                    assertTrue(cancelled.isCancelled)
                    assertEquals(0, cancelledClock.get())
                    val expected = ExpiryReviewEntry(id, "QA after", "", "件", 125,
                        ExpiryReviewTiming(at - 1, 0L, ExpiryReviewBand.EXPIRED))
                    assertEquals(listOf(expected), ready(active.await()))
                    assertEquals(1, readClock.get())
                    val afterBytes = snapshot(db)
                    val after = RecoverySnapshotDecoderV1.decode(afterBytes)
                    val changed = before.items.single().copy(name = "QA after", quantity = 1.25, productionDate = at - day - 1)
                    assertEquals(before.copy(items = listOf(changed)), after)
                    assertEquals(listOf(expected), ready(reader(db).observe()))
                    assertArrayEquals(afterBytes, snapshot(db))
                }
            }
        }
    }

    private class RollbackFixture : RuntimeException()

    @Test fun nestedReadsAcrossDispatcherRefuseUncommittedAndRollBack() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val id = db.withTransaction { db.itemDao().insert(item("QA before")) }
                val before = snapshot(db)
                val clock = AtomicInteger()
                val r = ExpiryReviewReader(db) { clock.incrementAndGet(); at }
                try {
                    db.withTransaction {
                        val row = requireNotNull(db.itemDao().getById(id))
                        db.itemDao().update(row.copy(name = "QA uncommitted"))
                        assertSame(ExpiryReviewObservation.ReadFailed, r.observe())
                        assertSame(ExpiryReviewObservation.ReadFailed, withContext(Dispatchers.Default) { r.observe() })
                        assertEquals(0, clock.get())
                        throw RollbackFixture()
                    }
                } catch (_: RollbackFixture) { }
                assertArrayEquals(before, snapshot(db))
                assertEquals("QA before", ready(r.observe()).single().name)
                assertEquals(1, clock.get())
            }
        }
    }

    @Test fun closedReaderAndCancellationBeforeReadNeverReturnAResult() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            val unopened = newDb()
            val unopenedClock = AtomicInteger()
            try {
                assertFalse(unopened.isOpen)
                assertSame(ExpiryReviewObservation.ReadFailed,
                    ExpiryReviewReader(unopened) { unopenedClock.incrementAndGet(); at }.observe())
                assertFalse(unopened.isOpen)
                assertEquals(0, unopenedClock.get())
            } finally { if (unopened.isOpen) unopened.close() }
            withDb { db ->
                val before = snapshot(db)
                val clock = AtomicInteger()
                val observedCancellation = AtomicBoolean(false)
                val r = ExpiryReviewReader(db) { clock.incrementAndGet(); at }
                coroutineScope {
                    val cancelled = launch(start = CoroutineStart.UNDISPATCHED) {
                        currentCoroutineContext().cancel()
                        try {
                            r.observe()
                            fail("Cancelled read must throw")
                        } catch (e: CancellationException) {
                            observedCancellation.set(true)
                            throw e
                        }
                    }
                    cancelled.join()
                    assertTrue(cancelled.isCancelled)
                }
                assertTrue(observedCancellation.get())
                assertEquals(0, clock.get())
                assertArrayEquals(before, snapshot(db))
                // Close only this fixture-owned in-memory DB, never a singleton.
                db.close()
                assertFalse(db.isOpen)
                assertSame(ExpiryReviewObservation.ReadFailed, r.observe())
                assertFalse(db.isOpen)
                assertEquals(0, clock.get())
            }
        }
    }
}
