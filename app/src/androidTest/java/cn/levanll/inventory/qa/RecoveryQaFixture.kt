package cn.levanll.inventory.qa

import androidx.sqlite.db.SupportSQLiteDatabase
import cn.levanll.inventory.domain.recovery.*

/** Existing independently verified in-memory fixture plus a distinct retained-zero row. */
internal object RecoveryQaFixture {
    fun baseModel() = RecoverySnapshotV1(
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

    private fun seedBase(sql: SupportSQLiteDatabase) {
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


    fun model(): RecoverySnapshotV1 {
        val base = baseModel()
        val retained = RecoveryItemRow(12L, "Synthetic retained zero", "", "g", null, 3L,
            0.0, 0.0, null, "Synthetic retained note", false, null, null,
            1760000000000L, 1760000000000L, null)
        val added = RecoveryStockRecordRow(25L, 12L, "IN", 1.0, 0.0, 1.0,
            null, "MANUAL", "Synthetic retained inbound", null, 1760000000000L)
        val removed = RecoveryStockRecordRow(26L, 12L, "OUT", -1.0, 1.0, 0.0,
            null, "MANUAL", "Synthetic retained outbound", null, 1760000000000L)
        return base.copy(items = (base.items + retained).sortedBy { it.id },
            records = base.records + listOf(added, removed),
            sequences = base.sequences.copy(stockRecord = 30L))
    }

    fun seed(sql: SupportSQLiteDatabase) {
        seedBase(sql)
        sql.execSQL("INSERT INTO item (id,name,spec,unit,barcode,category_id,quantity,low_threshold,image_uri,note,expiry_enabled,production_date,shelf_life_days,created_at,updated_at,deleted_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(12L, "Synthetic retained zero", "", "g", null, 3L, 0.0, 0.0,
                null, "Synthetic retained note", 0L, null, null, 1760000000000L, 1760000000000L, null))
        sql.execSQL("INSERT INTO stock_record (id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(25L, 12L, "IN", 1.0, 0.0, 1.0, null, "MANUAL", "Synthetic retained inbound", null, 1760000000000L))
        sql.execSQL("INSERT INTO stock_record (id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(26L, 12L, "OUT", -1.0, 1.0, 0.0, null, "MANUAL", "Synthetic retained outbound", null, 1760000000000L))
        sql.execSQL("INSERT INTO stock_record (id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at) SELECT 30,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at FROM stock_record WHERE id=25")
        sql.execSQL("DELETE FROM stock_record WHERE id=30")
    }
}
