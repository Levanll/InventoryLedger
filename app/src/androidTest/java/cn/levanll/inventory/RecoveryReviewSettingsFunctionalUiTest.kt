package cn.levanll.inventory

import android.database.Cursor
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.nio.ByteBuffer
import java.security.MessageDigest

/** QA only, actual Settings → explicit local review, synthetic private DB. */
@OptIn(ExperimentalTestApi::class)
class RecoveryReviewSettingsFunctionalUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    // Test-only all-six-table typed raw digest for malformed cases, no raw data exposed.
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

    private fun expectedReady(qa: RecoveryReviewUiQa, zh: Boolean, level: Int): Map<String, String> {
        val expected = qa.scopeText(zh)
        expected["ready"] = if (zh) "本次有界检查已完成，不会自动更新。" else "This bounded check completed. Results are not updated live."
        if (level == 0) expected["empty"] = if (zh) "本次检查未发现合约异常；不代表可以安全恢复。" else "No contract findings in this check. This does not establish restore safety."
        expected["overlap"] = if (zh) "阻断和警告可能涉及同一记录，数量不是互不重复的记录数。" else "Blockers and warnings may concern the same record. Counts are not distinct record totals."
        expected["blocker.heading"] = if (zh) "合约阻断" else "Contract blockers"
        fun finding(kind: String, code: String, label: String, count: Int) {
            expected["$kind.$code.label"] = label
            expected["$kind.$code.count"] = if (zh) "数量：$count" else "Count: $count"
        }
        if (level == 0) expected["blocker.empty"] = if (zh) "本次无阻断发现。" else "No blockers in this check."
        else {
            if (level == 2) finding("blocker", "incomplete_expiry", if (zh) "启用保质期但信息不完整" else "Incomplete enabled expiry data", 1)
            finding("blocker", "future_category_binding_item", if (zh) "商品缺失分类编号超出已分配上限" else "Missing category IDs above recorded limit (items)", 1)
            finding("blocker", "negative_item_quantity", if (zh) "账面库存为负" else "Negative item stock quantities", level)
        }
        expected["warning.heading"] = if (zh) "合约警告" else "Contract warnings"
        if (level == 0) expected["warning.empty"] = if (zh) "本次无警告发现。" else "No warnings in this check."
        else {
            if (level == 2) finding("warning", "incomplete_expiry", if (zh) "启用保质期但信息不完整" else "Incomplete enabled expiry data", 1)
            finding("warning", "negative_item_quantity", if (zh) "账面库存为负" else "Negative item stock quantities", level)
            finding("warning", "opaque_image_uri", if (zh) "含图片位置引用（未读取图片）" else "Image location references (images not read)", 1)
            finding("warning", "stale_item_category", if (zh) "商品引用缺失分类" else "Items reference missing categories", 1)
        }
        return expected
    }

    @Test fun explicitManualReviewEmptyFindingsRefreshAndMalformedNoPartialBothLanguages() {
        val qa = RecoveryReviewUiQa(compose)
        qa.checkEnvironment(setOf("normal"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            qa.awaitReady(vm)
            assertEquals(Lang.ZH, I18n.lang)
            val db = AppDatabase.get(qa.context)
            val before = qa.snapshot(db)
            val old = RecoverySnapshotDecoderV1.decode(before)
            assertTrue(old.items.isEmpty() && old.records.isEmpty())
            qa.openSettings(true)
            qa.assertDisclaimer(true)
            qa.openReview(true)
            qa.idle(true)
            assertArrayEquals(before, qa.snapshot(db))
            qa.check()
            qa.awaitTerminal()
            qa.entireReview(expectedReady(qa, true, 0))
            qa.closeReview()
            assertArrayEquals(before, qa.snapshot(db))

            // Fixture-owned synthetic insert only, never a review operation or user data.
            val id = runBlocking(Dispatchers.IO) {
                db.itemDao().insert(ItemEntity(name = "QA PRIVATE NAME", spec = "QA PRIVATE SPEC",
                    unit = "件", barcode = "QA PRIVATE BARCODE", note = "QA PRIVATE NOTE",
                    categoryId = old.sequences.category + 1, quantity = -1.0,
                    imageUri = "content://synthetic-review/opaque-private", createdAt = qa.at, updatedAt = qa.at))
            }
            var current = qa.snapshot(db)
            val inserted = RecoverySnapshotDecoderV1.decode(current)
            val item = inserted.items.single { it.id == id }
            assertEquals(old.sequences.item + 1, id)
            assertEquals(old.copy(items = listOf(item), sequences = old.sequences.copy(item = id)), inserted)
            qa.openReview(true)
            qa.idle(true)
            qa.check()
            qa.awaitTerminal()
            qa.entireReview(expectedReady(qa, true, 1))
            assertArrayEquals(current, qa.snapshot(db))

            val secondId = runBlocking(Dispatchers.IO) {
                db.itemDao().insert(ItemEntity(name = "QA SECOND PRIVATE", quantity = -2.0,
                    expiryEnabled = true, productionDate = null, shelfLifeDays = null,
                    createdAt = qa.at, updatedAt = qa.at))
            }
            val afterWriter = qa.snapshot(db)
            val after = RecoverySnapshotDecoderV1.decode(afterWriter)
            val second = after.items.single { it.id == secondId }
            assertEquals(id + 1, secondId)
            assertEquals(inserted.copy(items = (inserted.items + second).sortedBy { it.id },
                sequences = inserted.sequences.copy(item = secondId)), after)
            current = afterWriter
            qa.entireReview(expectedReady(qa, true, 1)) // old results until manual Check again
            qa.check()
            qa.awaitTerminal()
            qa.entireReview(expectedReady(qa, true, 2))
            qa.closeReview()
            assertArrayEquals(current, qa.snapshot(db))
            qa.changeLanguage(false)
            qa.assertDisclaimer(false)
            qa.openReview(false)
            qa.idle(false)
            qa.check()
            qa.awaitTerminal()
            qa.entireReview(expectedReady(qa, false, 2))
            qa.closeReview()
            assertArrayEquals(current, qa.snapshot(db))

            runBlocking(Dispatchers.IO) {
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE item SET note=X'4142' WHERE id=?", arrayOf(id))
                }
            }
            val malformed = runBlocking(Dispatchers.IO) { rawDigest(db) }
            for (zh in listOf(false, true)) {
                if (zh) qa.changeLanguage(true)
                qa.openReview(zh)
                qa.idle(zh)
                qa.check()
                qa.awaitTerminal()
                qa.entireReview(qa.scopeText(zh) + mapOf("unavailable" to if (zh)
                    "无法完成本次检查。没有部分结果，可手动重试。"
                    else "This check could not complete. No partial result. You can retry manually."))
                qa.closeReview()
                assertArrayEquals(malformed, runBlocking(Dispatchers.IO) { rawDigest(db) })
            }
            runBlocking(Dispatchers.IO) {
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE item SET note=? WHERE id=?", arrayOf(item.note, id))
                }
            }
            assertArrayEquals("fixture anomaly restoration leaves exact canonical snapshot", current, qa.snapshot(db))
            qa.assertDisclaimer(true)
        }
    }
}
