package cn.levanll.inventory

import android.os.Build
import android.content.pm.ApplicationInfo
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.recovery.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/** Synthetic in-memory Room only. Never calls AppDatabase.get or opens inventory.db. */
class RecoveryCaptureRoomTest {
    private fun disposableDb(): AppDatabase {
        val inst = InstrumentationRegistry.getInstrumentation()
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.VERSION.SDK_INT == 34 &&
            inst.targetContext.packageName == "cn.levanll.inventory.next" &&
            (inst.targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        return Room.inMemoryDatabaseBuilder(inst.targetContext, AppDatabase::class.java).build()
            .also { it.openHelper.writableDatabase } // Explicit synthetic open before capture.
    }

    private fun synthetic() = RecoverySnapshotV1(
        createdAt = 1760000000000L,
        appVersion = "synthetic",
        sequences = RecoverySequences(77L, 9007199254740994L,
            24L, 31L, 41L),
        categories = listOf(
            RecoveryCategoryRow(
                id = 1L,
                name = "Synthetic root",
                parentId = null,
                depth = 1,
                source = "user",
                icon = null,
                sort = 100,
                createdAt = 1760000000000L
            ),
            RecoveryCategoryRow(
                id = 2L,
                name = "Synthetic root",
                parentId = null,
                depth = 1,
                source = "user",
                icon = null,
                sort = 100,
                createdAt = 1760000000000L
            ),
            RecoveryCategoryRow(
                id = 3L,
                name = "Synthetic sub",
                parentId = 1L,
                depth = 2,
                source = "user",
                icon = null,
                sort = 100,
                createdAt = 1760000000000L
            )
        ),
        items = listOf(
            RecoveryItemRow(
                id = 11L,
                name = "Synthetic 茶",
                spec = "100 g",
                unit = "g",
                barcode = "QA0001",
                categoryId = 3L,
                quantity = 2.5,
                lowThreshold = 0.0,
                imageUri = null,
                note = "Synthetic only\n备注",
                expiryEnabled = false,
                productionDate = null,
                shelfLifeDays = null,
                createdAt = 1760000000000L,
                updatedAt = 1760000000000L,
                deletedAt = null
            ),
            RecoveryItemRow(
                id = 9007199254740993L,
                name = "Synthetic 茶",
                spec = "100 g",
                unit = "g",
                barcode = "QA0001",
                categoryId = 77L,
                quantity = 0.0,
                lowThreshold = 0.0,
                imageUri = "content://synthetic/opaque",
                note = "Synthetic only\n备注",
                expiryEnabled = false,
                productionDate = null,
                shelfLifeDays = null,
                createdAt = 1760000000000L,
                updatedAt = 1760000000000L,
                deletedAt = 1760000000000L
            )
        ),
        records = listOf(
            RecoveryStockRecordRow(
                id = 21L,
                itemId = 11L,
                type = "IN",
                delta = 1.0,
                beforeQty = 0.0,
                afterQty = 1.0,
                batchId = null,
                reason = null,
                note = "Synthetic record",
                revertedBy = 22L,
                createdAt = 1760000000000L
            ),
            RecoveryStockRecordRow(
                id = 22L,
                itemId = 11L,
                type = "OUT",
                delta = -1.0,
                beforeQty = 1.0,
                afterQty = 0.0,
                batchId = null,
                reason = "REVERT",
                note = "Synthetic record",
                revertedBy = null,
                createdAt = 1760000000000L
            ),
            RecoveryStockRecordRow(
                id = 23L,
                itemId = 11L,
                type = "ADJUST",
                delta = 2.5,
                beforeQty = 0.0,
                afterQty = 2.5,
                batchId = null,
                reason = null,
                note = "Synthetic record",
                revertedBy = null,
                createdAt = 1760000000000L
            ),
            RecoveryStockRecordRow(
                id = 24L,
                itemId = 9007199254740993L,
                type = "IN",
                delta = 1.0,
                beforeQty = 0.0,
                afterQty = 1.0,
                batchId = null,
                reason = null,
                note = "Synthetic record",
                revertedBy = null,
                createdAt = 1760000000000L
            )
        ),
        rules = listOf(
            RecoveryCategoryRuleRow(
                id = 31L,
                token = "qa",
                categoryId = 77L,
                weight = 1.0,
                source = "learned",
                hitCount = 1,
                updatedAt = 1760000000000L
            )
        ),
        memos = listOf(
            RecoveryFormMemoRow(
                key = "last_category_id",
                value = "77",
                updatedAt = 1760000000000L
            ),
            RecoveryFormMemoRow(
                key = "seed_version",
                value = "2",
                updatedAt = 1760000000000L
            ),
            RecoveryFormMemoRow(
                key = "",
                value = "\u0000\b\t\n\u000c\r\u001f\\\"",
                updatedAt = 1760000000000L
            ),
            RecoveryFormMemoRow(
                key = "𐀀",
                value = "Synthetic supplementary key",
                updatedAt = 1760000000000L
            )
        ),
        barcodes = listOf(
            RecoveryBarcodeMemoRow(
                id = 41L,
                barcode = "QA0001",
                name = "Synthetic 茶",
                brand = null,
                spec = "100 g",
                categoryId = 77L,
                hitCount = 1,
                source = "local",
                updatedAt = 1760000000000L
            )
        )
    )

    private fun seed(sql: SupportSQLiteDatabase) {
        sql.execSQL("INSERT INTO category (\"id\",\"name\",\"parent_id\",\"depth\",\"source\",\"icon\",\"sort\",\"created_at\") VALUES (?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(1L, "Synthetic root", null, 1, "user", null, 100, 1760000000000L))
        sql.execSQL("INSERT INTO category (\"id\",\"name\",\"parent_id\",\"depth\",\"source\",\"icon\",\"sort\",\"created_at\") VALUES (?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(2L, "Synthetic root", null, 1, "user", null, 100, 1760000000000L))
        sql.execSQL("INSERT INTO category (\"id\",\"name\",\"parent_id\",\"depth\",\"source\",\"icon\",\"sort\",\"created_at\") VALUES (?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(3L, "Synthetic sub", 1L, 2, "user", null, 100, 1760000000000L))
        sql.execSQL("INSERT INTO item (\"id\",\"name\",\"spec\",\"unit\",\"barcode\",\"category_id\",\"quantity\",\"low_threshold\",\"image_uri\",\"note\",\"expiry_enabled\",\"production_date\",\"shelf_life_days\",\"created_at\",\"updated_at\",\"deleted_at\") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(11L, "Synthetic 茶", "100 g", "g", "QA0001", 3L, 2.5, 0.0, null, "Synthetic only\n备注", 0L, null, null, 1760000000000L, 1760000000000L, null))
        sql.execSQL("INSERT INTO item (\"id\",\"name\",\"spec\",\"unit\",\"barcode\",\"category_id\",\"quantity\",\"low_threshold\",\"image_uri\",\"note\",\"expiry_enabled\",\"production_date\",\"shelf_life_days\",\"created_at\",\"updated_at\",\"deleted_at\") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(9007199254740993L, "Synthetic 茶", "100 g", "g", "QA0001", 77L, 0.0, 0.0, "content://synthetic/opaque", "Synthetic only\n备注", 0L, null, null, 1760000000000L, 1760000000000L, 1760000000000L))
        sql.execSQL("INSERT INTO stock_record (\"id\",\"item_id\",\"type\",\"delta\",\"before_qty\",\"after_qty\",\"batch_id\",\"reason\",\"note\",\"reverted_by\",\"created_at\") VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(21L, 11L, "IN", 1.0, 0.0, 1.0, null, null, "Synthetic record", 22L, 1760000000000L))
        sql.execSQL("INSERT INTO stock_record (\"id\",\"item_id\",\"type\",\"delta\",\"before_qty\",\"after_qty\",\"batch_id\",\"reason\",\"note\",\"reverted_by\",\"created_at\") VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(22L, 11L, "OUT", -1.0, 1.0, 0.0, null, "REVERT", "Synthetic record", null, 1760000000000L))
        sql.execSQL("INSERT INTO stock_record (\"id\",\"item_id\",\"type\",\"delta\",\"before_qty\",\"after_qty\",\"batch_id\",\"reason\",\"note\",\"reverted_by\",\"created_at\") VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(23L, 11L, "ADJUST", 2.5, 0.0, 2.5, null, null, "Synthetic record", null, 1760000000000L))
        sql.execSQL("INSERT INTO stock_record (\"id\",\"item_id\",\"type\",\"delta\",\"before_qty\",\"after_qty\",\"batch_id\",\"reason\",\"note\",\"reverted_by\",\"created_at\") VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(24L, 9007199254740993L, "IN", 1.0, 0.0, 1.0, null, null, "Synthetic record", null, 1760000000000L))
        sql.execSQL("INSERT INTO category_rule (\"id\",\"token\",\"category_id\",\"weight\",\"source\",\"hit_count\",\"updated_at\") VALUES (?,?,?,?,?,?,?)",
            arrayOf<Any?>(31L, "qa", 77L, 1.0, "learned", 1, 1760000000000L))
        sql.execSQL("INSERT INTO form_memo (\"key\",\"value\",\"updated_at\") VALUES (?,?,?)",
            arrayOf<Any?>("last_category_id", "77", 1760000000000L))
        sql.execSQL("INSERT INTO form_memo (\"key\",\"value\",\"updated_at\") VALUES (?,?,?)",
            arrayOf<Any?>("seed_version", "2", 1760000000000L))
        sql.execSQL("INSERT INTO form_memo (\"key\",\"value\",\"updated_at\") VALUES (?,?,?)",
            arrayOf<Any?>("", "\u0000\b\t\n\u000c\r\u001f\\\"", 1760000000000L))
        sql.execSQL("INSERT INTO form_memo (\"key\",\"value\",\"updated_at\") VALUES (?,?,?)",
            arrayOf<Any?>("𐀀", "Synthetic supplementary key", 1760000000000L))
        sql.execSQL("INSERT INTO barcode_memo (\"id\",\"barcode\",\"name\",\"brand\",\"spec\",\"category_id\",\"hit_count\",\"source\",\"updated_at\") VALUES (?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(41L, "QA0001", "Synthetic 茶", null, "100 g", 77L, 1, "local", 1760000000000L))
        // Real high-water marks above existing IDs via insert/delete in this synthetic DB.
        sql.execSQL("INSERT INTO category (id,name,parent_id,depth,source,icon,sort,created_at) " +
            "SELECT 77,name,parent_id,depth,source,icon,sort,created_at FROM category WHERE id=1")
        sql.execSQL("DELETE FROM category WHERE id=77")
        sql.execSQL("INSERT INTO item (id,\"name\",\"spec\",\"unit\",\"barcode\",\"category_id\",\"quantity\",\"low_threshold\",\"image_uri\",\"note\",\"expiry_enabled\",\"production_date\",\"shelf_life_days\",\"created_at\",\"updated_at\",\"deleted_at\") SELECT 9007199254740994,\"name\",\"spec\",\"unit\",\"barcode\",\"category_id\",\"quantity\",\"low_threshold\",\"image_uri\",\"note\",\"expiry_enabled\",\"production_date\",\"shelf_life_days\",\"created_at\",\"updated_at\",\"deleted_at\" FROM item WHERE id=11")
        sql.execSQL("DELETE FROM item WHERE id=9007199254740994")
    }

    @Test fun captureAllSixTablesAndDeletedHistoryConsistently() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            db.withTransaction { seed(db.openHelper.writableDatabase) }
            val capture = RecoveryCapture(db)
            val expected = synthetic()
            val raw = capture.capture(expected.appVersion, expected.createdAt)
            assertArrayEquals(expected.encode(), raw)
            assertArrayEquals(raw, capture.capture(expected.appVersion, expected.createdAt))
            // Nested capture is deliberately unsupported (could export uncommitted writes).
            db.withTransaction {
                val result = runCatching { capture.capture(expected.appVersion, expected.createdAt) }
                assertEquals("recovery_nested_transaction", result.exceptionOrNull()?.message)
            }
        } finally {
            db.close()
        }
    }

    @Test fun captureWaitsForCompetingWriterAndNeverReturnsMixedSnapshot() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            db.withTransaction { seed(db.openHelper.writableDatabase) }
            val capture = RecoveryCapture(db)
            val old = synthetic()
            coroutineScope {
                val halfway = CompletableDeferred<Unit>()
                val finish = CompletableDeferred<Unit>()
                val writer = async {
                    db.withTransaction {
                        val sql = db.openHelper.writableDatabase
                        sql.execSQL("UPDATE item SET quantity=3.5 WHERE id=11")
                        halfway.complete(Unit)
                        withTimeout(10_000) { finish.await() }
                        sql.execSQL("INSERT INTO stock_record (id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at) " +
                            "VALUES (25,11,'IN',1.0,2.5,3.5,NULL,NULL,'Synthetic writer',NULL,1760000000000)")
                    }
                }
                try {
                    withTimeout(10_000) { halfway.await() }
                    // UNDISPATCHED invokes capture immediately until real suspension,
                    // rather than relying on a delay to schedule the reader.
                    val reader = async(start = CoroutineStart.UNDISPATCHED) {
                        capture.capture(old.appVersion, old.createdAt)
                    }
                    assertFalse(reader.isCompleted)
                    finish.complete(Unit)
                    withTimeout(10_000) { writer.await() }
                    val expected = old.copy(
                        items = old.items.map { if (it.id == 11L) it.copy(quantity = 3.5) else it },
                        records = old.records + RecoveryStockRecordRow(25,11,"IN",1.0,2.5,3.5,
                            null,null,"Synthetic writer",null,1760000000000),
                        sequences = old.sequences.copy(stockRecord = 25)
                    )
                    assertArrayEquals(expected.encode(), withTimeout(10_000) { reader.await() })
                } finally {
                    finish.complete(Unit)
                }
            } // child writer/reader joined before DB close
        } finally {
            db.close()
        }
    }

    @Test fun nestedDispatcherContextCannotExportRollbackState() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            db.withTransaction { seed(db.openHelper.writableDatabase) }
            val capture = RecoveryCapture(db)
            val baseline = synthetic()
            val escaped = AtomicBoolean(false)
            val rollback = runCatching {
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE item SET quantity=9.0 WHERE id=11")
                    withContext(Dispatchers.Default) {
                        // This thread-local test alone is precisely insufficient.
                        assertFalse(db.inTransaction())
                        val attempt = runCatching {
                            capture.capture(baseline.appVersion, baseline.createdAt)
                            escaped.set(true)
                        }
                        assertEquals("recovery_nested_transaction", attempt.exceptionOrNull()?.message)
                    }
                    throw IllegalStateException("synthetic_rollback")
                }
            }
            assertEquals("synthetic_rollback", rollback.exceptionOrNull()?.message)
            assertFalse(escaped.get())
            assertArrayEquals(baseline.encode(), capture.capture(baseline.appVersion, baseline.createdAt))
        } finally {
            db.close()
        }
    }

    @Test fun cancelledQueuedCaptureDoesNotReturnBytes() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            db.withTransaction { seed(db.openHelper.writableDatabase) }
            val capture = RecoveryCapture(db)
            val baseline = synthetic()
            val escaped = AtomicBoolean(false)
            coroutineScope {
                val held = CompletableDeferred<Unit>()
                val finish = CompletableDeferred<Unit>()
                val writer = async {
                    db.withTransaction {
                        held.complete(Unit)
                        withTimeout(10_000) { finish.await() }
                    }
                }
                try {
                    withTimeout(10_000) { held.await() }
                    val reader = async(start = CoroutineStart.UNDISPATCHED) {
                        capture.capture(baseline.appVersion, baseline.createdAt)
                        escaped.set(true)
                    }
                    assertFalse(reader.isCompleted)
                    reader.cancel()
                    finish.complete(Unit)
                    withTimeout(10_000) {
                        reader.cancelAndJoin()
                        writer.await()
                    }
                    assertTrue(reader.isCancelled)
                    assertFalse(escaped.get())
                } finally {
                    finish.complete(Unit)
                }
            }
            assertArrayEquals(baseline.encode(), capture.capture(baseline.appVersion, baseline.createdAt))
        } finally {
            db.close()
        }
    }

    @Test fun emptyDbAndBoundedMalformedSourceFailClosed() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            val capture = RecoveryCapture(db)
            val empty = RecoverySnapshotV1(1760000000000, "synthetic", RecoverySequences(0,0,0,0,0),
                emptyList(),emptyList(),emptyList(),emptyList(),emptyList(),emptyList())
            assertArrayEquals(empty.encode(), capture.capture(empty.appVersion, empty.createdAt))
            db.withTransaction { seed(db.openHelper.writableDatabase) }
            val baseline = synthetic()
            suspend fun reject(sql: String, args: Array<Any?>, code: String) {
                db.withTransaction { db.openHelper.writableDatabase.execSQL(sql,args) }
                val result = runCatching { capture.capture(baseline.appVersion, baseline.createdAt) }
                assertEquals(code, result.exceptionOrNull()?.message)
            }
            reject("UPDATE item SET note=? WHERE id=11", arrayOf("x".repeat(65_537)), "recovery_text_limit")
            reject("UPDATE item SET note=CAST(X'80' AS TEXT) WHERE id=11", emptyArray(), "recovery_utf8")
            reject("UPDATE item SET note=X'4142' WHERE id=11", emptyArray(), "recovery_text_type")
            db.withTransaction {
                db.openHelper.writableDatabase.execSQL("UPDATE item SET note=? WHERE id=11",
                    arrayOf<Any?>(baseline.items.first().note))
            }
            assertArrayEquals(baseline.encode(), capture.capture(baseline.appVersion, baseline.createdAt))
            reject("DELETE FROM sqlite_sequence WHERE name='item'", emptyArray(), "recovery_sequence_missing")
        } finally {
            db.close()
        }
    }
}
