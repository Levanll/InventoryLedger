package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.CategoryRuleEntity
import cn.levanll.inventory.data.entity.FormMemoEntity
import cn.levanll.inventory.data.entity.BarcodeMemoEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Synthetic in-memory DB only: never opens the installed app database. */
class PhysicalCountServiceRoomTest {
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

    private suspend fun seed(db: AppDatabase, name: String = "Synthetic count item",
        qty: Double = 5.0, expiry: Boolean = false, history: Boolean = true): Long =
        db.withTransaction {
            val id = db.itemDao().insert(ItemEntity(
                name = name, spec = "synthetic", unit = "克", barcode = "QA-$name",
                quantity = qty, note = "synthetic note", lowThreshold = 0.5,
                expiryEnabled = expiry, productionDate = if (expiry) at else null,
                shelfLifeDays = if (expiry) 30 else null, createdAt = at, updatedAt = at
            ))
            if (history && qty != 0.0) db.recordDao().insert(StockRecordEntity(
                itemId = id, type = RecType.IN, delta = qty, beforeQty = 0.0,
                afterQty = qty, createdAt = at
            ))
            id
        }

    private fun service(db: AppDatabase, now: Long = at + 100) = PhysicalCountService(db) { now }
    private suspend fun ready(s: PhysicalCountService, id: Long): CountPreview =
        (s.preview(id) as CountPreviewResult.Ready).preview
    private suspend fun snapshot(db: AppDatabase) = RecoveryCapture(db).capture("synthetic-physical-count", at)
    private suspend fun rejectUnchanged(db: AppDatabase, s: PhysicalCountService, p: CountPreview,
        cents: Long, reason: CountRefusal) {
        val before = snapshot(db)
        assertEquals(CountApplyResult.Refused(reason), s.confirm(p, cents))
        assertArrayEquals(before, snapshot(db))
    }

    @Test fun actualSignedCountLedgerZeroAndNoChangeDoNotBecomeConsumption() = runBlocking(Dispatchers.IO) {
        withTimeout(45_000) {
            withDb { db ->
                val id = seed(db)
                val other = seed(db, "Other synthetic item", 2.0)
                db.withTransaction {
                    val categoryId = db.categoryDao().insert(CategoryEntity(name = "Synthetic category", createdAt = at))
                    db.itemDao().update(db.itemDao().getById(id)!!.copy(categoryId = categoryId))
                    db.categoryDao().insertRule(CategoryRuleEntity(token = "Synthetic", categoryId = categoryId, updatedAt = at))
                    db.categoryDao().insertMemo(FormMemoEntity(key = "synthetic-key", value = "synthetic-value", updatedAt = at))
                    db.barcodeDao().insert(BarcodeMemoEntity(barcode = "QA-other-memo", name = "Other memo", updatedAt = at))
                }
                val otherBefore = db.itemDao().getById(other)
                val otherLedger = db.recordDao().listByItem(other, 10)
                val s = service(db)
                val first = ready(s, id)
                assertEquals("克", first.item.unit)
                val original = db.itemDao().getById(id)!!
                val before = snapshot(db)
                val allBefore = RecoverySnapshotDecoderV1.decode(before)
                assertEquals(CountApplyResult.NoChange, s.confirm(first, 500))
                assertArrayEquals(before, snapshot(db))
                fun expectedSteps() = listOf(725L, 310L, 0L, 1L)
                var previous = 500L
                for (next in expectedSteps()) {
                    val result = s.confirm(ready(s, id), next) as CountApplyResult.Saved
                    assertEquals(previous, result.beforeCents)
                    assertEquals(next, result.afterCents)
                    val row = db.recordDao().listByItem(id, 10).first { it.id == result.recordId }
                    assertEquals(RecType.ADJUST, row.type)
                    assertEquals(PhysicalCountAudit.REASON, row.reason)
                    assertEquals(PhysicalCountAudit.NOTE, row.note)
                    assertEquals((next - previous) / 100.0, row.delta, 0.0)
                    assertEquals(previous / 100.0, row.beforeQty, 0.0)
                    assertEquals(next / 100.0, row.afterQty, 0.0)
                    assertNull(row.batchId)
                    assertNull(row.revertedBy)
                    val current = db.itemDao().getById(id)!!
                    assertEquals(original.copy(quantity = next / 100.0, updatedAt = at + 100), current)
                    previous = next
                }
                val aggregates = db.recordDao().monthlyByItem(at - 1, at + 101)
                val target = aggregates.single { it.itemId == id }
                assertEquals(5.0, target.inQty, 0.0)
                assertEquals(0.0, target.outQty, 0.0)
                assertEquals(-4.99, target.adjustQty, 1e-9)
                assertEquals(0.01, target.netDelta, 1e-9)
                assertEquals(0.01, target.endQty, 0.0)
                assertTrue(db.recordDao().monthlyConsumption(at - 1, at + 101).isEmpty())
                assertEquals(otherBefore, db.itemDao().getById(other))
                assertEquals(otherLedger, db.recordDao().listByItem(other, 10))
                val allAfter = RecoverySnapshotDecoderV1.decode(snapshot(db))
                assertEquals(allBefore.categories, allAfter.categories)
                assertEquals(allBefore.rules, allAfter.rules)
                assertEquals(allBefore.memos, allAfter.memos)
                assertEquals(allBefore.barcodes, allAfter.barcodes)
                assertEquals(allBefore.items.filter { it.id != id }, allAfter.items.filter { it.id != id })
                assertEquals(allBefore.records, allAfter.records.filter { it.reason != PhysicalCountAudit.REASON })
                assertEquals(allBefore.sequences.copy(stockRecord = allAfter.sequences.stockRecord), allAfter.sequences)
                val countId = db.recordDao().listByItem(id, 10).first().id
                val after = snapshot(db)
                try {
                    InventoryService(db).revertRecord(countId)
                    fail("generic count undo must refuse")
                } catch (e: AppException) {
                    assertEquals(ErrCode.INVALID_ARG, e.code)
                }
                assertArrayEquals(after, snapshot(db))
            }
        }
    }

    @Test fun expiryIncreaseArchivedMissingInvalidCountsAndNoOpAreSafe() = runBlocking(Dispatchers.IO) {
        withTimeout(45_000) {
            withDb { db ->
                val s = service(db)
                val id = seed(db, expiry = true)
                val p = ready(s, id)
                rejectUnchanged(db, s, p, 501, CountRefusal.EXPIRY_INCREASE)
                rejectUnchanged(db, s, p, -1, CountRefusal.INVALID_COUNT)
                rejectUnchanged(db, s, p, COUNT_MAX_CENTS + 1, CountRefusal.INVALID_COUNT)
                val before = db.itemDao().getById(id)!!
                assertTrue(s.confirm(p, 0) is CountApplyResult.Saved)
                assertEquals(before.copy(quantity = 0.0, updatedAt = at + 100), db.itemDao().getById(id))
                rejectUnchanged(db, s, ready(s, id), 1, CountRefusal.EXPIRY_INCREASE)
                val zero = seed(db, "Active zero", 0.0)
                assertTrue(s.confirm(ready(s, zero), 1) is CountApplyResult.Saved)
                val beforeArchive = ready(s, zero)
                db.withTransaction { db.itemDao().softDelete(zero, at + 100) }
                val deleted = snapshot(db)
                assertEquals(CountPreviewResult.Refused(CountRefusal.ARCHIVED), s.preview(zero))
                assertEquals(CountApplyResult.Refused(CountRefusal.ARCHIVED), s.confirm(beforeArchive, 2))
                assertEquals(CountPreviewResult.Refused(CountRefusal.MISSING), s.preview(Long.MAX_VALUE))
                assertArrayEquals(deleted, snapshot(db))
            }
        }
    }

    @Test fun sameQuantityAbaAndHistoricalMutationIncludingReusedIdAreStale() = runBlocking(Dispatchers.IO) {
        withTimeout(45_000) {
            withDb { db ->
                val id = seed(db)
                val s = service(db)
                val p = ready(s, id)
                db.withTransaction {
                    // Same final qty and updatedAt, two actual additional movements.
                    db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.IN,
                        delta = 1.0, beforeQty = 5.0, afterQty = 6.0, createdAt = at))
                    db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.OUT,
                        delta = -1.0, beforeQty = 6.0, afterQty = 5.0, createdAt = at))
                    db.itemDao().setQuantity(id, 5.0, at)
                }
                rejectUnchanged(db, s, p, 500, CountRefusal.STALE)
                val markedBefore = ready(s, id)
                val records = db.recordDao().listByItem(id, 10)
                val first = records.last()
                val last = records.first()
                db.withTransaction { db.recordDao().markReverted(listOf(first.id), last.id) }
                val markedAfter = ready(s, id)
                assertEquals(markedBefore.ledger.maxId, markedAfter.ledger.maxId)
                assertEquals(markedBefore.ledger.rowCount, markedAfter.ledger.rowCount)
                assertNotEquals(markedBefore.ledger.digest, markedAfter.ledger.digest)
                rejectUnchanged(db, s, markedBefore, 600, CountRefusal.STALE)

                val bitsBefore = ready(s, id)
                val earlier = records[1]
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE stock_record SET delta=? WHERE id=?",
                        arrayOf(1.0000000000000002, earlier.id))
                }
                val bitsAfter = ready(s, id)
                assertEquals(bitsBefore.ledger.rowCount, bitsAfter.ledger.rowCount)
                assertEquals(bitsBefore.ledger.maxId, bitsAfter.ledger.maxId)
                assertNotEquals(bitsBefore.ledger.digest, bitsAfter.ledger.digest)
                rejectUnchanged(db, s, bitsBefore, 600, CountRefusal.STALE)
                val reuseBefore = ready(s, id)
                db.withTransaction {
                    // Synthetic corruption/reuse simulation only; never in product.
                    db.openHelper.writableDatabase.execSQL("DELETE FROM stock_record WHERE id=?",
                        arrayOf(earlier.id))
                    db.recordDao().insert(earlier.copy(reason = "synthetic changed provenance"))
                }
                val reuseAfter = ready(s, id)
                assertEquals(reuseBefore.ledger.maxId, reuseAfter.ledger.maxId)
                assertEquals(reuseBefore.ledger.rowCount, reuseAfter.ledger.rowCount)
                assertNotEquals(reuseBefore.ledger.digest, reuseAfter.ledger.digest)
                rejectUnchanged(db, s, reuseBefore, 600, CountRefusal.STALE)
                val deleteBefore = ready(s, id)
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("DELETE FROM stock_record WHERE id=?",
                        arrayOf(earlier.id))
                }
                rejectUnchanged(db, s, deleteBefore, 600, CountRefusal.STALE)
            }
        }
    }

    @Test fun changedUnitAndOtherItemWriterAreHandledWithoutOverwrite() = runBlocking(Dispatchers.IO) {
        withTimeout(45_000) {
            withDb { db ->
                val id = seed(db)
                val other = seed(db, "Unrelated synthetic item")
                val s = service(db)
                val p = ready(s, id)
                db.withTransaction {
                    db.itemDao().update(db.itemDao().getById(id)!!.copy(unit = "毫升"))
                }
                rejectUnchanged(db, s, p, 600, CountRefusal.STALE)
                val fresh = ready(s, id)
                db.withTransaction {
                    db.itemDao().setQuantity(other, 4.0, at + 101)
                    db.recordDao().insert(StockRecordEntity(itemId = other, type = RecType.OUT,
                        delta = -1.0, beforeQty = 5.0, afterQty = 4.0, createdAt = at + 101))
                }
                val otherRow = db.itemDao().getById(other)
                val otherLedger = db.recordDao().listByItem(other, 10)
                assertTrue(s.confirm(fresh, 600) is CountApplyResult.Saved)
                assertEquals(otherRow, db.itemDao().getById(other))
                assertEquals(otherLedger, db.recordDao().listByItem(other, 10))
                assertEquals("毫升", db.itemDao().getById(id)!!.unit)
            }
        }
    }

    @Test fun twoConcurrentConfirmsOnlyOneCanWrite() = runBlocking(Dispatchers.IO) {
        withTimeout(45_000) {
            withDb { db ->
                val id = seed(db)
                val s = service(db)
                val p = ready(s, id)
                val results = coroutineScope {
                    val a = async(start = CoroutineStart.UNDISPATCHED) { s.confirm(p, 600) }
                    val b = async(start = CoroutineStart.UNDISPATCHED) { s.confirm(p, 700) }
                    listOf(a.await(), b.await())
                }
                val saved = results.filterIsInstance<CountApplyResult.Saved>().single()
                assertEquals(CountApplyResult.Refused(CountRefusal.STALE),
                    results.filterIsInstance<CountApplyResult.Refused>().single())
                assertEquals(saved.afterCents / 100.0, db.itemDao().getById(id)!!.quantity, 0.0)
                assertEquals(1, db.recordDao().listByItem(id, 10).count { it.reason == PhysicalCountAudit.REASON })
            }
        }
    }

    @Test fun queuedCancellationAndNestedTransactionDoNotExposeOrApplyCount() = runBlocking(Dispatchers.IO) {
        withTimeout(45_000) {
            withDb { db ->
                val id = seed(db)
                val s = service(db)
                val p = ready(s, id)
                val before = snapshot(db)
                coroutineScope {
                    val entered = CompletableDeferred<Unit>()
                    val release = CompletableDeferred<Unit>()
                    val writer = async {
                        db.withTransaction {
                            entered.complete(Unit)
                            release.await()
                        }
                    }
                    entered.await()
                    val queued = async(start = CoroutineStart.UNDISPATCHED) { s.confirm(p, 600) }
                    assertFalse(queued.isCompleted)
                    // Request cancellation before allowing the transaction to run.
                    queued.cancel()
                    release.complete(Unit)
                    queued.join()
                    writer.await()
                }
                assertArrayEquals(before, snapshot(db))
                db.withTransaction {
                    withContext(Dispatchers.Default) {
                        try {
                            s.preview(id)
                            fail("inherited transaction must be rejected")
                        } catch (_: IllegalStateException) { }
                        try {
                            s.confirm(p, 600)
                            fail("inherited transaction must be rejected")
                        } catch (_: IllegalStateException) { }
                    }
                }
                assertArrayEquals(before, snapshot(db))
            }
        }
    }

    @Test fun clockBackwardsAndFaultedInsertOrReadbackRollback() = runBlocking(Dispatchers.IO) {
        withTimeout(45_000) {
            withDb { db ->
                val id = seed(db)
                db.withTransaction {
                    db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.ADJUST,
                        delta = 0.0, beforeQty = 5.0, afterQty = 5.0, createdAt = at + 50))
                }
                val backwards = service(db, at + 49)
                rejectUnchanged(db, backwards, ready(backwards, id), 600, CountRefusal.CLOCK_BACKWARDS)
                val s = service(db, at + 50)
                val p = ready(s, id)
                val before = snapshot(db)
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL(
                        "CREATE TRIGGER count_insert_fault BEFORE INSERT ON stock_record WHEN NEW.reason='COUNT' BEGIN SELECT RAISE(ABORT,'synthetic fault'); END")
                }
                try { s.confirm(p, 600); fail("insert fault must propagate") }
                catch (_: android.database.sqlite.SQLiteException) { }
                assertArrayEquals(before, snapshot(db))
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("DROP TRIGGER count_insert_fault")
                    db.openHelper.writableDatabase.execSQL(
                        "CREATE TRIGGER count_audit_fault AFTER INSERT ON stock_record WHEN NEW.reason='COUNT' BEGIN UPDATE stock_record SET note='synthetic changed' WHERE id=NEW.id; END")
                }
                try { s.confirm(p, 600); fail("readback fault must propagate") }
                catch (_: IllegalStateException) { }
                assertArrayEquals(before, snapshot(db))
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("DROP TRIGGER count_audit_fault")
                    db.openHelper.writableDatabase.execSQL(
                        "CREATE TRIGGER count_history_fault AFTER INSERT ON stock_record WHEN NEW.reason='COUNT' BEGIN UPDATE stock_record SET reason='changed' WHERE item_id=NEW.item_id AND id<>NEW.id; END")
                }
                try { s.confirm(p, 600); fail("prior ledger tampering must propagate") }
                catch (_: IllegalStateException) { }
                assertArrayEquals(before, snapshot(db))
                db.withTransaction { db.openHelper.writableDatabase.execSQL("DROP TRIGGER count_history_fault") }
                assertTrue(s.confirm(p, 600) is CountApplyResult.Saved)
            }
        }
    }

    @Test fun malformedTypedProjectionAndOversizedBlobRefuseWithoutRepair() = runBlocking(Dispatchers.IO) {
        withTimeout(45_000) {
            withDb { db ->
                val id = seed(db)
                val s = service(db)
                fun scalar(sql: String): String = db.openHelper.readableDatabase.query(sql).use { c ->
                    check(c.moveToFirst()); c.getString(0)
                }
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE item SET quantity=zeroblob(1000000) WHERE id=?", arrayOf(id))
                }
                assertEquals(CountPreviewResult.Refused(CountRefusal.MALFORMED), s.preview(id))
                assertEquals("blob:1000000", db.withTransaction {
                    scalar("SELECT typeof(quantity)||':'||length(quantity) FROM item WHERE id=$id")
                })
                for (q in listOf(-1.0, 1.001, 1000000.0, Double.POSITIVE_INFINITY)) {
                    db.withTransaction { db.itemDao().setQuantity(id, q, at) }
                    assertEquals(CountPreviewResult.Refused(CountRefusal.MALFORMED), s.preview(id))
                }
                db.withTransaction {
                    db.itemDao().setQuantity(id, 5.0, at)
                    db.openHelper.writableDatabase.execSQL("UPDATE item SET unit=CAST(x'80' AS TEXT) WHERE id=?", arrayOf(id))
                }
                assertEquals(CountPreviewResult.Refused(CountRefusal.MALFORMED), s.preview(id))
                assertEquals("80", db.withTransaction { scalar("SELECT hex(CAST(unit AS BLOB)) FROM item WHERE id=$id") })
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE item SET unit='克', barcode=zeroblob(4097) WHERE id=?", arrayOf(id))
                }
                assertEquals(CountPreviewResult.Refused(CountRefusal.MALFORMED), s.preview(id))
                assertEquals("blob:4097", db.withTransaction {
                    scalar("SELECT typeof(barcode)||':'||length(barcode) FROM item WHERE id=$id")
                })
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE item SET barcode=NULL WHERE id=?", arrayOf(id))
                    db.openHelper.writableDatabase.execSQL("UPDATE stock_record SET delta=zeroblob(1000000) WHERE item_id=?", arrayOf(id))
                }
                assertEquals(CountPreviewResult.Refused(CountRefusal.MALFORMED), s.preview(id))
                assertEquals("blob:1000000", db.withTransaction {
                    scalar("SELECT typeof(delta)||':'||length(delta) FROM stock_record WHERE item_id=$id")
                })
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE stock_record SET delta=5.0, reason=CAST(zeroblob(65) AS TEXT) WHERE item_id=?", arrayOf(id))
                }
                assertEquals(CountPreviewResult.Refused(CountRefusal.MALFORMED), s.preview(id))
                assertEquals("65", db.withTransaction { scalar("SELECT length(CAST(reason AS BLOB)) FROM stock_record WHERE item_id=$id") })
            }
        }
    }

    @Test fun exactTenThousandHistoryBoundAndIndexedCapPlusOne() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val id = seed(db, history = false)
                val s = service(db)
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.execSQL(
                        "WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM n WHERE x<10000) " +
                            "INSERT INTO stock_record(item_id,type,delta,before_qty,after_qty,created_at) " +
                            "SELECT ?, 'ADJUST', 0, 5, 5, ? FROM n", arrayOf(id, at))
                    sql.query("EXPLAIN QUERY PLAN SELECT id, delta FROM stock_record INDEXED BY index_stock_record_item_id_created_at WHERE item_id=? ORDER BY created_at ASC,id ASC LIMIT 10001",
                        arrayOf(id)).use { cursor ->
                        val details = buildList { while (cursor.moveToNext()) add(cursor.getString(3)) }
                        assertTrue(details.any { it.contains("index_stock_record_item_id_created_at") })
                        assertTrue(details.none { it.contains("TEMP B-TREE") })
                    }
                }
                val p = ready(s, id)
                assertEquals(10000, p.ledger.rowCount)
                assertEquals(CountApplyResult.NoChange, s.confirm(p, 500))
                assertEquals(CountApplyResult.Refused(CountRefusal.HISTORY_LIMIT), s.confirm(p, 600))
                assertEquals(p, ready(s, id))
                db.withTransaction {
                    db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.ADJUST,
                        delta = 0.0, beforeQty = 5.0, afterQty = 5.0, createdAt = at))
                }
                assertEquals(CountPreviewResult.Refused(CountRefusal.HISTORY_LIMIT), s.preview(id))
                assertEquals(CountApplyResult.Refused(CountRefusal.HISTORY_LIMIT), s.confirm(p, 600))
                db.withTransaction {
                    db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM stock_record WHERE item_id=?", arrayOf(id)).use {
                        assertTrue(it.moveToFirst())
                        assertEquals(10001L, it.getLong(0))
                    }
                }
                assertEquals(5.0, db.itemDao().getById(id)!!.quantity, 0.0)
            }
        }
    }
    @Test fun unrelatedHistoryAboveCapDoesNotInvalidateOrContributeToTargetCount() = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            withDb { db ->
                val target = seed(db, "Target synthetic", 5.0)
                val s = service(db)
                val expected = ready(s, target)
                val other = seed(db, "Unrelated large synthetic history", 5.0, history = false)
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL(
                        "WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM n WHERE x<10001) " +
                            "INSERT INTO stock_record(item_id,type,delta,before_qty,after_qty,created_at) " +
                            "SELECT ?, 'ADJUST', 0, 5, 5, ? FROM n", arrayOf(other, at))
                }
                val otherItem = db.itemDao().getById(other)
                // A fixed, bounded synthetic-only oracle over every other row.
                // Product code never reads this item's oversized history while applying target.
                suspend fun verifyOther(): Pair<Long, Long> = db.withTransaction {
                    db.openHelper.readableDatabase.query(
                        "SELECT id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at " +
                            "FROM stock_record WHERE item_id=? ORDER BY id ASC LIMIT 10002", arrayOf(other)
                    ).use { cursor ->
                        var count = 0
                        var first = 0L
                        var last = 0L
                        while (cursor.moveToNext()) {
                            val id = cursor.getLong(0)
                            if (count == 0) first = id else assertEquals(last + 1, id)
                            last = id
                            assertEquals(other, cursor.getLong(1))
                            assertEquals(RecType.ADJUST, cursor.getString(2))
                            assertEquals(0.0, cursor.getDouble(3), 0.0)
                            assertEquals(5.0, cursor.getDouble(4), 0.0)
                            assertEquals(5.0, cursor.getDouble(5), 0.0)
                            for (i in 6..9) assertTrue(cursor.isNull(i))
                            assertEquals(at, cursor.getLong(10))
                            count++
                        }
                        assertEquals(10001, count)
                        first to last
                    }
                }
                val unrelatedRows = verifyOther()
                assertEquals(CountPreviewResult.Refused(CountRefusal.HISTORY_LIMIT), s.preview(other))
                assertEquals(expected, ready(s, target))
                val saved = s.confirm(expected, 450) as CountApplyResult.Saved
                assertEquals(500L, saved.beforeCents)
                assertEquals(450L, saved.afterCents)
                assertEquals(4.5, db.itemDao().getById(target)!!.quantity, 0.0)
                assertEquals(otherItem, db.itemDao().getById(other))
                assertEquals(unrelatedRows, verifyOther())
            }
        }
    }

    @Test fun displayedIdentityCategoryBarcodeAndExpiryTupleChangesRefuseWithoutWrites() = runBlocking(Dispatchers.IO) {
        withTimeout(45_000) {
            withDb { db ->
                val id = seed(db)
                val s = service(db)
                val categories = db.withTransaction {
                    listOf(db.categoryDao().insert(CategoryEntity(name = "Synthetic A", createdAt = at)),
                        db.categoryDao().insert(CategoryEntity(name = "Synthetic B", createdAt = at)))
                }
                // Every edit leaves quantity, updatedAt and ledger unchanged,
                // making the expected item metadata digest the reason for refusal.
                val edits: List<(ItemEntity) -> ItemEntity> = listOf(
                    { it.copy(name = "Changed synthetic item") },
                    { it.copy(spec = "Changed synthetic spec") },
                    { it.copy(categoryId = categories[0]) },
                    { it.copy(categoryId = categories[1]) },
                    { it.copy(barcode = "changed-synthetic-code") },
                    { it.copy(expiryEnabled = true, productionDate = at, shelfLifeDays = 30) },
                    { it.copy(productionDate = at + 86_400_000L) },
                    { it.copy(shelfLifeDays = 60) },
                    { it.copy(expiryEnabled = false, productionDate = null, shelfLifeDays = null) }
                )
                for (edit in edits) {
                    val old = ready(s, id)
                    db.withTransaction { db.itemDao().update(edit(db.itemDao().getById(id)!!)) }
                    val fresh = ready(s, id)
                    assertEquals(old.item.quantityCents, fresh.item.quantityCents)
                    assertEquals(old.item.updatedAt, fresh.item.updatedAt)
                    assertEquals(old.ledger, fresh.ledger)
                    assertNotEquals(old.item.metadataDigest, fresh.item.metadataDigest)
                    rejectUnchanged(db, s, old, 400, CountRefusal.STALE)
                    // Even a would-be no-op must not acknowledge a stale item.
                    rejectUnchanged(db, s, old, 500, CountRefusal.STALE)
                }
            }
        }
    }
}
