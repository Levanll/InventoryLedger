package cn.levanll.inventory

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

/** Actual bilingual review layout including representative longest fixed finding labels. */
@OptIn(ExperimentalTestApi::class)
class RecoveryReviewSettingsGeometryUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun expected(qa: RecoveryReviewUiQa, zh: Boolean): Map<String, String> {
        val map = qa.scopeText(zh)
        map["ready"] = if (zh) "本次有界检查已完成，不会自动更新。" else "This bounded check completed. Results are not updated live."
        map["overlap"] = if (zh) "阻断和警告可能涉及同一记录，数量不是互不重复的记录数。" else "Blockers and warnings may concern the same record. Counts are not distinct record totals."
        fun finding(kind: String, code: String, label: String) {
            map["$kind.$code.label"] = label
            map["$kind.$code.count"] = if (zh) "数量：1" else "Count: 1"
        }
        map["blocker.heading"] = if (zh) "合约阻断" else "Contract blockers"
        finding("blocker", "future_category_binding_barcode_memo", if (zh) "条码备忘缺失分类编号超出已分配上限" else "Missing category IDs above recorded limit (barcode memos)")
        finding("blocker", "future_category_binding_category_rule", if (zh) "规则缺失分类编号超出已分配上限" else "Missing category IDs above recorded limit (rules)")
        finding("blocker", "future_category_binding_item", if (zh) "商品缺失分类编号超出已分配上限" else "Missing category IDs above recorded limit (items)")
        finding("blocker", "future_category_binding_last_memo", if (zh) "上次分类缺失编号超出已分配上限" else "Missing last category ID above recorded limit")
        finding("blocker", "incomplete_expiry", if (zh) "启用保质期但信息不完整" else "Incomplete enabled expiry data")
        finding("blocker", "negative_item_quantity", if (zh) "账面库存为负" else "Negative item stock quantities")
        finding("blocker", "negative_record_balance", if (zh) "出入库记录余额为负" else "Negative recorded stock balances")
        map["warning.heading"] = if (zh) "合约警告" else "Contract warnings"
        finding("warning", "incomplete_expiry", if (zh) "启用保质期但信息不完整" else "Incomplete enabled expiry data")
        finding("warning", "negative_item_quantity", if (zh) "账面库存为负" else "Negative item stock quantities")
        finding("warning", "negative_record_balance", if (zh) "出入库记录余额为负" else "Negative recorded stock balances")
        finding("warning", "opaque_image_uri", if (zh) "含图片位置引用（未读取图片）" else "Image location references (images not read)")
        finding("warning", "stale_barcode_memo_category", if (zh) "条码备忘引用缺失分类" else "Barcode memos reference missing categories")
        finding("warning", "stale_category_rule_category", if (zh) "分类规则引用缺失分类" else "Category rules reference missing categories")
        finding("warning", "stale_item_category", if (zh) "商品引用缺失分类" else "Items reference missing categories")
        finding("warning", "stale_last_category", if (zh) "上次分类引用缺失或异常" else "Last category reference missing or invalid")
        return map
    }

    @Test fun recoveryReviewGeometryFullTextControlsAndSnapshotsBothLanguages() {
        val qa = RecoveryReviewUiQa(compose)
        qa.checkEnvironment(setOf("normal", "stacked", "compact"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            var density = 0f
            scenario.onActivity {
                check(qa.exactConfiguration(it.resources.configuration))
                density = it.resources.displayMetrics.density
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            qa.awaitReady(vm)
            assertEquals(Lang.ZH, I18n.lang)
            val db = AppDatabase.get(qa.context)
            val initial = RecoverySnapshotDecoderV1.decode(qa.snapshot(db))
            assertTrue(initial.items.isEmpty() && initial.records.isEmpty() && initial.barcodes.isEmpty())
            assertTrue(initial.memos.none { it.key == "last_category_id" })
            val stale = initial.sequences.category + 1
            runBlocking(Dispatchers.IO) {
                db.withTransaction {
                    val item = db.itemDao().insert(ItemEntity(name = "QA PRIVATE ITEM",
                        spec = "QA PRIVATE SPEC", note = "QA PRIVATE NOTE", barcode = "QA PRIVATE BARCODE",
                        quantity = -1.0, categoryId = stale, imageUri = "content://synthetic-review/private",
                        expiryEnabled = true, productionDate = null, shelfLifeDays = null, createdAt = qa.at, updatedAt = qa.at))
                    val sql = db.openHelper.writableDatabase
                    sql.execSQL("INSERT INTO stock_record (item_id,type,delta,before_qty,after_qty,created_at) VALUES (?,'ADJUST',-1.0,-1.0,-2.0,?)",
                        arrayOf(item, qa.at))
                    sql.execSQL("INSERT INTO category_rule (token,category_id,weight,source,hit_count,updated_at) VALUES ('QA PRIVATE RULE',?,1.0,'learned',1,?)",
                        arrayOf(stale, qa.at))
                    sql.execSQL("INSERT INTO barcode_memo (barcode,name,brand,spec,category_id,hit_count,source,updated_at) VALUES ('QA PRIVATE CODE','QA PRIVATE NAME',NULL,'QA PRIVATE SPEC',?,1,'local',?)",
                        arrayOf(stale, qa.at))
                    sql.execSQL("INSERT INTO form_memo (key,value,updated_at) VALUES ('last_category_id',?,?)",
                        arrayOf(stale.toString(), qa.at))
                }
            }
            val before = qa.snapshot(db)
            qa.openSettings(true)
            for (zh in listOf(true, false)) {
                if (!zh) qa.changeLanguage(false)
                qa.assertDisclaimer(zh)
                scenario.onActivity { check(qa.exactConfiguration(it.resources.configuration)) }
                qa.openReview(zh)
                qa.idle(zh)
                qa.check()
                qa.awaitTerminal()
                val check = compose.onNodeWithTag("recovery.review.check")
                val close = compose.onNodeWithTag("recovery.review.close")
                val list = compose.onNodeWithTag("recovery.review.list")
                val cb = qa.visibleBounds(check, "manual refresh", 48f)
                val xb = qa.visibleBounds(close, "close", 48f)
                val view = list.fetchSemanticsNode().boundsInRoot
                assertTrue("controls outside the actual scroll viewport", view.bottom <= cb.top && cb.bottom <= xb.top)
                assertTrue("usable scroll viewport", view.height >= 48f * density)
                val checkLabel = if (zh) "重新检查" else "Check again"
                val closeLabel = if (zh) "关闭" else "Close"
                qa.fullText(compose.onNode(hasText(checkLabel) and hasAnyAncestor(hasTestTag("recovery.review.check")), useUnmergedTree = true),
                    "manual refresh label", checkLabel)
                qa.fullText(compose.onNode(hasText(closeLabel) and hasAnyAncestor(hasTestTag("recovery.review.close")), useUnmergedTree = true),
                    "close label", closeLabel)
                qa.entireReview(expected(qa, zh))
                assertEquals(cb, qa.visibleBounds(check, "manual refresh after scroll", 48f))
                assertEquals(xb, qa.visibleBounds(close, "close after scroll", 48f))
                qa.check()
                qa.awaitTerminal()
                qa.reviewText("ready", if (zh) "本次有界检查已完成，不会自动更新。" else "This bounded check completed. Results are not updated live.")
                qa.closeReview()
                assertArrayEquals(before, qa.snapshot(db))
            }
        }
    }
}
