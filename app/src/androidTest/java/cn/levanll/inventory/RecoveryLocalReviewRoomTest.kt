package cn.levanll.inventory

import android.os.Build
import android.database.Cursor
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
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Synthetic in-memory Room only. Never calls AppDatabase.get or opens inventory.db. */
class RecoveryLocalReviewRoomTest {
    private fun assertVirginPrivateDb() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val path = ctx.getDatabasePath("inventory.db")
        check(listOf(path, File(path.path + "-wal"), File(path.path + "-shm"),
            File(path.path + "-journal")).none { it.exists() })
    }

    private fun disposableDb(): AppDatabase {
        val inst = InstrumentationRegistry.getInstrumentation()
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            inst.targetContext.packageName == "cn.levanll.inventory.next" &&
            (inst.targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        assertVirginPrivateDb()
        return Room.inMemoryDatabaseBuilder(inst.targetContext, AppDatabase::class.java).build()
            .also { it.openHelper.writableDatabase }
    }

    private fun close(db: AppDatabase) {
        db.close()
        assertVirginPrivateDb()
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

    private val version = "synthetic"
    private val fixedAt = 1760000000000L
    private val baseWarnings = mapOf(
        RecoveryPreflightFinding.OPAQUE_IMAGE_URI to 1,
        RecoveryPreflightFinding.STALE_BARCODE_MEMO_CATEGORY to 1,
        RecoveryPreflightFinding.STALE_CATEGORY_RULE_CATEGORY to 1,
        RecoveryPreflightFinding.STALE_ITEM_CATEGORY to 1,
        RecoveryPreflightFinding.STALE_LAST_CATEGORY to 1
    )

    private suspend fun wire(db: AppDatabase): ByteArray =
        RecoveryCapture(db).capture(version, fixedAt)

    private fun report(
        observation: RecoveryLocalObservation,
        blockers: Map<RecoveryPreflightFinding, Int>,
        warnings: Map<RecoveryPreflightFinding, Int>
    ) {
        assertTrue(observation is RecoveryLocalObservation.Ready)
        val counts = (observation as RecoveryLocalObservation.Ready).report
        assertEquals(blockers, counts.blockers)
        assertEquals(warnings, counts.warnings)
        assertEquals(blockers.keys.map { it.code }.sorted(), counts.blockers.keys.map { it.code })
        assertEquals(warnings.keys.map { it.code }.sorted(), counts.warnings.keys.map { it.code })
        assertFalse(observation.toString().contains("Synthetic"))
        assertFalse(observation.toString().contains("content://"))
        assertFalse(observation.toString().contains("9007199254740993"))
        assertFalse(observation.toString().contains("QA0001"))
    }

    /** Independent test-only typed streaming digest, including malformed stored bytes.
     * No RecoveryCapture dependence: strict capture cannot represent invalid rows.
     * Column identifiers are fixed below; text is compared as original SQLite UTF-8
     * bytes, not via getString/Unicode replacement. Numeric types and bits are framed.
     * No digest/raw values are logged. All data is owned synthetic in-memory Room only.
     */
    private data class RawTable(val name: String, val columns: List<String>, val order: String)
    private val rawTables = listOf(
        RawTable("category", listOf("id","name","parent_id","depth","source","icon","sort","created_at"), "id"),
        RawTable("item", listOf("id","name","spec","unit","barcode","category_id","quantity","low_threshold",
            "image_uri","note","expiry_enabled","production_date","shelf_life_days","created_at","updated_at","deleted_at"), "id"),
        RawTable("stock_record", listOf("id","item_id","type","delta","before_qty","after_qty","batch_id",
            "reason","note","reverted_by","created_at"), "id"),
        RawTable("category_rule", listOf("id","token","category_id","weight","source","hit_count","updated_at"), "id"),
        RawTable("form_memo", listOf("key","value","updated_at"), "key"),
        RawTable("barcode_memo", listOf("id","barcode","name","brand","spec","category_id","hit_count","source","updated_at"), "id"),
        RawTable("sqlite_sequence", listOf("name","seq"), "name")
    )

    private suspend fun rawDigest(db: AppDatabase): ByteArray = db.withTransaction {
        val digest = MessageDigest.getInstance("SHA-256")
        val num = ByteBuffer.allocate(8)
        fun number(v: Long) {
            num.clear()
            num.putLong(v)
            digest.update(num.array())
        }
        fun bytes(v: ByteArray) { number(v.size.toLong()); digest.update(v) }
        fun text(v: String) = bytes(v.toByteArray(Charsets.UTF_8))
        fun q(v: String) = "\"$v\""
        val sql = db.openHelper.readableDatabase
        for (table in rawTables) {
            text(table.name)
            number(table.columns.size.toLong())
            table.columns.forEach(::text)
            val projection = table.columns.flatMap {
                val c = q(it)
                listOf("typeof($c)", "CASE WHEN typeof($c)='text' THEN CAST($c AS BLOB) ELSE $c END")
            }.joinToString(",")
            var count = 0L
            sql.query("SELECT $projection FROM ${q(table.name)} ORDER BY ${q(table.order)}").use { c ->
                while (c.moveToNext()) {
                    count++
                    number(count)
                    table.columns.indices.forEach { index ->
                        val type = c.getString(index * 2)
                        val col = index * 2 + 1
                        text(type)
                        when (type) {
                            "null" -> assertEquals(Cursor.FIELD_TYPE_NULL, c.getType(col))
                            "integer" -> {
                                assertEquals(Cursor.FIELD_TYPE_INTEGER, c.getType(col))
                                number(c.getLong(col))
                            }
                            "real" -> {
                                assertEquals(Cursor.FIELD_TYPE_FLOAT, c.getType(col))
                                number(c.getDouble(col).toRawBits())
                            }
                            "text", "blob" -> {
                                assertEquals(Cursor.FIELD_TYPE_BLOB, c.getType(col))
                                bytes(c.getBlob(col))
                            }
                            else -> error("unknown synthetic storage type")
                        }
                    }
                }
            }
            number(count)
        }
        digest.digest()
    }

    @Test fun exactSixTableReviewMatchesExpectedCountsAndPreservesSnapshot() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            db.withTransaction { seed(db.openHelper.writableDatabase) }
            val before = wire(db)
            assertArrayEquals(synthetic().encode(), before)
            val expected = RecoveryPreflightV1.inspect(before.copyOf())
            val result = RecoveryLocalReview(db).observe(version)
            report(result, emptyMap(), baseWarnings)
            assertEquals(expected, (result as RecoveryLocalObservation.Ready).report)
            assertArrayEquals(before, wire(db))
        } finally { close(db) }
    }

    @Test fun validEmptyAndMissingSeedAreDistinctFromUnavailable() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            val review = RecoveryLocalReview(db)
            val empty = wire(db)
            report(review.observe(version), mapOf(RecoveryPreflightFinding.UNSUPPORTED_SEED_VERSION to 1), emptyMap())
            assertArrayEquals(empty, wire(db))
            db.withTransaction {
                db.openHelper.writableDatabase.execSQL(
                    "INSERT INTO form_memo (key,value,updated_at) VALUES ('seed_version','2',?)", arrayOf(fixedAt))
            }
            val seeded = wire(db)
            report(review.observe(version), emptyMap(), emptyMap())
            assertArrayEquals(seeded, wire(db))
        } finally { close(db) }
    }

    @Test fun knownQuarantineAndWarningsAreCountedWithoutRepair() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                seed(sql)
                // All mutations here belong only to this known synthetic fixture.
                sql.execSQL("UPDATE sqlite_sequence SET seq=3 WHERE name='category'")
                sql.execSQL("UPDATE category SET depth=2 WHERE id=1")
                sql.execSQL("UPDATE item SET quantity=-1.0,expiry_enabled=1,production_date=NULL,shelf_life_days=0 WHERE id=11")
                sql.execSQL("UPDATE stock_record SET before_qty=-1.0,after_qty=-2.0 WHERE id=21")
                sql.execSQL("UPDATE form_memo SET value='02' WHERE key='seed_version'")
                sql.execSQL("INSERT INTO form_memo (key,value,updated_at) VALUES ('default_low_threshold','NaN',?)", arrayOf(fixedAt))
            }
            val both = mapOf(
                RecoveryPreflightFinding.CATEGORY_DEPTH_MISMATCH to 2,
                RecoveryPreflightFinding.NEGATIVE_RECORD_BALANCE to 1,
                RecoveryPreflightFinding.NEGATIVE_ITEM_QUANTITY to 1,
                RecoveryPreflightFinding.INCOMPLETE_EXPIRY to 1
            )
            val blockers = both + mapOf(
                RecoveryPreflightFinding.FUTURE_CATEGORY_BINDING_ITEM to 1,
                RecoveryPreflightFinding.FUTURE_CATEGORY_BINDING_CATEGORY_RULE to 1,
                RecoveryPreflightFinding.FUTURE_CATEGORY_BINDING_BARCODE_MEMO to 1,
                RecoveryPreflightFinding.FUTURE_CATEGORY_BINDING_LAST_MEMO to 1,
                RecoveryPreflightFinding.UNSUPPORTED_SEED_VERSION to 1,
                RecoveryPreflightFinding.UNSUPPORTED_DEFAULT_THRESHOLD to 1
            )
            val before = wire(db)
            val result = RecoveryLocalReview(db).observe(version)
            report(result, blockers, baseWarnings + both)
            assertEquals(RecoveryPreflightV1.inspect(before.copyOf()), (result as RecoveryLocalObservation.Ready).report)
            assertArrayEquals(before, wire(db))
        } finally { close(db) }
    }

    @Test fun malformedTextOversizeAndMissingSequenceAreUnavailableWithoutMutation() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            db.withTransaction { seed(db.openHelper.writableDatabase) }
            val original = wire(db)
            val review = RecoveryLocalReview(db)
            suspend fun refuseAndRestore(statement: String, args: Array<Any?>) {
                db.withTransaction { db.openHelper.writableDatabase.execSQL(statement, args) }
                val before = rawDigest(db)
                assertSame(RecoveryLocalObservation.Unavailable, review.observe(version))
                assertArrayEquals("complete raw typed digest must remain unchanged", before, rawDigest(db))
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE item SET note=? WHERE id=11",
                        arrayOf<Any?>(synthetic().items.first().note))
                }
                assertArrayEquals(original, wire(db))
            }
            refuseAndRestore("UPDATE item SET note=X'4142' WHERE id=11", emptyArray())
            refuseAndRestore("UPDATE item SET note=CAST(X'80' AS TEXT) WHERE id=11", emptyArray())
            refuseAndRestore("UPDATE item SET note=? WHERE id=11", arrayOf("x".repeat(65_537)))
            db.withTransaction { db.openHelper.writableDatabase.execSQL("DELETE FROM sqlite_sequence WHERE name='item'") }
            val missing = rawDigest(db)
            assertSame(RecoveryLocalObservation.Unavailable, review.observe(version))
            assertArrayEquals(missing, rawDigest(db))
            db.withTransaction {
                db.openHelper.writableDatabase.execSQL("INSERT INTO sqlite_sequence(name,seq) VALUES ('item',?)",
                    arrayOf(synthetic().sequences.item))
            }
            assertArrayEquals(original, wire(db))
        } finally { close(db) }
    }

    @Test fun actualAggregateRowCapRefusesWholeSnapshotWithoutMutation() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                sql.compileStatement("INSERT INTO form_memo (key,value,updated_at) VALUES (?,?,?)").use { stmt ->
                    for (n in 1..100_001) {
                        stmt.bindString(1, "qa_$n")
                        stmt.bindString(2, "x")
                        stmt.bindLong(3, fixedAt)
                        stmt.executeInsert()
                    }
                }
                sql.query("SELECT COUNT(*) FROM form_memo").use {
                    assertTrue(it.moveToFirst()); assertEquals(100_001L, it.getLong(0)); assertFalse(it.moveToNext())
                }
            }
            val before = rawDigest(db)
            assertSame(RecoveryLocalObservation.Unavailable, RecoveryLocalReview(db).observe(version))
            assertArrayEquals(before, rawDigest(db))
        } finally { close(db) }
    }

    @Test fun actualAggregateByteCapRefusesWholeSnapshotWithoutMutation() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                val payload = "x".repeat(65_536)
                sql.compileStatement("INSERT INTO form_memo (key,value,updated_at) VALUES (?,?,?)").use { stmt ->
                    for (n in 1..129) {
                        stmt.bindString(1, "qa_$n")
                        stmt.bindString(2, payload)
                        stmt.bindLong(3, fixedAt)
                        stmt.executeInsert()
                    }
                }
                sql.query("SELECT COUNT(*),MAX(LENGTH(CAST(value AS BLOB))),SUM(LENGTH(CAST(value AS BLOB))) FROM form_memo").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(129L, it.getLong(0))
                    assertEquals(65_536L, it.getLong(1))
                    assertEquals(8_454_144L, it.getLong(2))
                    assertFalse(it.moveToNext())
                }
            }
            val before = rawDigest(db)
            assertSame(RecoveryLocalObservation.Unavailable, RecoveryLocalReview(db).observe(version))
            assertArrayEquals(before, rawDigest(db))
        } finally { close(db) }
    }

    @Test fun nestedCurrentAndInheritedTransactionRefuseWithoutPublishingRollbackRows() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            db.withTransaction { seed(db.openHelper.writableDatabase) }
            val before = wire(db)
            val review = RecoveryLocalReview(db)
            val rollback = runCatching {
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE item SET quantity=-9.0 WHERE id=11")
                    assertTrue(db.inTransaction())
                    assertSame(RecoveryLocalObservation.Unavailable, review.observe(version))
                    withContext(Dispatchers.Default) {
                        assertFalse(db.inTransaction())
                        assertSame(RecoveryLocalObservation.Unavailable, review.observe(version))
                    }
                    throw IllegalStateException("synthetic_rollback")
                }
            }
            assertEquals("synthetic_rollback", rollback.exceptionOrNull()?.message)
            assertArrayEquals(before, wire(db))
        } finally { close(db) }
    }

    @Test fun reviewWaitsForCompetingWriterAndReportsOnlyCommittedCompleteCounts() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            db.withTransaction { seed(db.openHelper.writableDatabase) }
            val old = synthetic()
            assertArrayEquals(old.encode(), wire(db))
            val review = RecoveryLocalReview(db)
            coroutineScope {
                val halfway = CompletableDeferred<Unit>()
                val finish = CompletableDeferred<Unit>()
                val writer = async {
                    db.withTransaction {
                        val sql = db.openHelper.writableDatabase
                        sql.execSQL("UPDATE form_memo SET value='02' WHERE key='seed_version'")
                        halfway.complete(Unit)
                        withTimeout(15_000) { finish.await() }
                        sql.execSQL("INSERT INTO form_memo (key,value,updated_at) VALUES ('default_low_threshold','NaN',?)", arrayOf(fixedAt))
                    }
                }
                try {
                    withTimeout(10_000) { halfway.await() }
                    val reader = async(start = CoroutineStart.UNDISPATCHED) { review.observe(version) }
                    assertFalse(reader.isCompleted)
                    assertTrue("gate released once", finish.complete(Unit))
                    withTimeout(15_000) { writer.await() }
                    report(withTimeout(15_000) { reader.await() }, mapOf(
                        RecoveryPreflightFinding.UNSUPPORTED_SEED_VERSION to 1,
                        RecoveryPreflightFinding.UNSUPPORTED_DEFAULT_THRESHOLD to 1
                    ), baseWarnings)
                    val expected = old.copy(memos = old.memos.map {
                        if (it.key == "seed_version") it.copy(value = "02") else it
                    } + RecoveryFormMemoRow("default_low_threshold", "NaN", fixedAt))
                    assertArrayEquals(expected.encode(), wire(db))
                } finally { finish.complete(Unit) }
            }
        } finally { close(db) }
    }

    @Test fun cancelledQueuedReviewDoesNotPublishCountsOrMutateDatabase() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        try {
            db.withTransaction { seed(db.openHelper.writableDatabase) }
            val before = wire(db)
            val review = RecoveryLocalReview(db)
            val escaped = AtomicBoolean(false)
            coroutineScope {
                val held = CompletableDeferred<Unit>()
                val finish = CompletableDeferred<Unit>()
                val writer = async {
                    db.withTransaction {
                        held.complete(Unit)
                        withTimeout(15_000) { finish.await() }
                    }
                }
                try {
                    withTimeout(10_000) { held.await() }
                    val reader = async(start = CoroutineStart.UNDISPATCHED) {
                        review.observe(version)
                        escaped.set(true)
                    }
                    assertFalse(reader.isCompleted)
                    reader.cancel()
                    assertTrue("gate released once", finish.complete(Unit))
                    withTimeout(15_000) { reader.cancelAndJoin(); writer.await() }
                    assertTrue(reader.isCancelled)
                    assertFalse(escaped.get())
                } finally { finish.complete(Unit) }
            }
            assertArrayEquals(before, wire(db))
        } finally { close(db) }
    }

    @Test fun closedSyntheticDatabaseIsUnavailableAndIsNotReopened() = runBlocking(Dispatchers.IO) {
        val db = disposableDb()
        val review = RecoveryLocalReview(db)
        close(db)
        assertFalse(db.isOpen)
        assertSame(RecoveryLocalObservation.Unavailable, review.observe(version))
        assertFalse(db.isOpen)
        assertVirginPrivateDb()
    }
}
