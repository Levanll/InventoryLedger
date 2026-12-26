package cn.levanll.inventory.qa

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import cn.levanll.inventory.MainActivity
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import cn.levanll.inventory.domain.recovery.RecoveryWire
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.RECOVERY_DOCUMENT_FILENAME
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/** One real Next app, test provider only, on the exact fresh synthetic QA emulator. */
class RecoveryExportActivityQaTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = inst.targetContext
    private val device get() = UiDevice.getInstance(inst)
    private lateinit var pickerPackage: String
    private lateinit var pickerComponent: String

    private fun marker(name: String) {
        // Instrumentation status, not raw logcat, no synthetic data or URI.
        inst.sendStatus(2, android.os.Bundle().apply { putString("qa_recovery_marker", name) })
    }

    private fun requireFresh() {
        marker("PREFLIGHT_ARGUMENT")
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true")
        marker("PREFLIGHT_TARGET_ID")
        check(exactQaDevice(context, "cn.levanll.inventory.next"))
        marker("PREFLIGHT_TEST_ID")
        check(exactQaDevice(inst.context, "cn.levanll.inventory.next.test"))
        marker("PREFLIGHT_DB_ABSENT")
        val db = context.getDatabasePath("inventory.db")
        check(listOf("", "-wal", "-shm", "-journal").none { File(db.path + it).exists() })
        marker("PREFLIGHT_PREFS_ABSENT")
        check(prefs().isEmpty())
        // The owned host resolved the exact CreateDocument intent and checked
        // its actual system-package membership. App-local resolveActivity
        // can be visibility-filtered on target SDK 30+, unlike actual launch.
        marker("PREFLIGHT_PICKER_PIN")
        pickerPackage = checkNotNull(InstrumentationRegistry.getArguments().getString("expectedPickerPackage"))
        pickerComponent = checkNotNull(InstrumentationRegistry.getArguments().getString("expectedPickerComponent"))
        check(pickerComponent.substringBefore('/') == pickerPackage && pickerComponent in setOf(
            "com.android.documentsui/com.android.documentsui.picker.PickActivity",
            "com.google.android.documentsui/com.android.documentsui.picker.PickActivity",
            "com.google.android.documentsui/com.google.android.documentsui.picker.PickActivity"))
        marker("FRESH_OWNED")
    }

    private fun prefs(): Map<String, String> {
        val data = File(context.applicationInfo.dataDir).canonicalFile
        val folder = File(data, "shared_prefs")
        if (!folder.exists()) return emptyMap()
        check(folder.canonicalFile.parentFile == data && folder.isDirectory)
        return checkNotNull(folder.listFiles()).associate { f ->
            check(f.name in setOf("i18n.xml", "update_check.xml") &&
                f.canonicalFile.parentFile == folder.canonicalFile && f.isFile && f.length() <= 65536)
            f.name to RecoveryWire.sha256(f.readBytes())
        }
    }

    private data class Cell(val type: Int, val value: Any?)
    private fun snapshot(db: AppDatabase): Map<String, List<List<Cell>>> = runBlocking {
        db.withTransaction {
            val sql = db.openHelper.readableDatabase
            check(sql.inTransaction())
            fun rows(query: String): List<List<Cell>> = sql.query(query).use { c ->
                buildList {
                    while (c.moveToNext()) add((0 until c.columnCount).map { i ->
                        val type = c.getType(i)
                        Cell(type, when (type) {
                            Cursor.FIELD_TYPE_NULL -> null
                            Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                            Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i).toRawBits()
                            Cursor.FIELD_TYPE_STRING -> c.getString(i)
                            else -> error("qa_unexpected_storage_type")
                        })
                    })
                }
            }
            check(rows("PRAGMA user_version") == listOf(listOf(Cell(Cursor.FIELD_TYPE_INTEGER,4L))))
            check(rows("PRAGMA integrity_check") == listOf(listOf(Cell(Cursor.FIELD_TYPE_STRING,"ok"))))
            check(rows("PRAGMA foreign_key_check").isEmpty())
            val tables = listOf("category", "item", "stock_record", "category_rule", "form_memo", "barcode_memo")
            val result = linkedMapOf<String, List<List<Cell>>>()
            for (table in tables) {
                val order = if (table == "form_memo") "[key] COLLATE BINARY" else "id"
                result[table] = rows("SELECT * FROM $table ORDER BY $order")
                check(result.getValue(table).isNotEmpty())
                result["schema_$table"] = rows("PRAGMA table_info($table)")
                result["fk_$table"] = rows("PRAGMA foreign_key_list($table)")
                result["idx_$table"] = rows("PRAGMA index_list($table)")
            }
            result["schema"] = rows("SELECT type,name,tbl_name,sql FROM sqlite_schema ORDER BY type,name,tbl_name")
            result["sequence"] = rows("SELECT name,seq FROM sqlite_sequence ORDER BY name COLLATE BINARY")
            result["room"] = rows("SELECT id,identity_hash FROM room_master_table ORDER BY id")
            result["locale"] = rows("SELECT locale FROM android_metadata ORDER BY locale")
            result
        }
    }

    private fun seed(db: AppDatabase) = runBlocking {
        db.withTransaction { RecoveryQaFixture.seed(db.openHelper.writableDatabase) }
        val expected = RecoveryQaFixture.model()
        val exact = RecoveryCapture(db).capture(expected.appVersion, expected.createdAt)
        check(exact.contentEquals(expected.encode())) { "qa_seed_mismatch" }
    }

    private fun tabRole() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun buttonRole() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun openRecovery() {
        val stats = hasText("统计") and tabRole()
        compose.onAllNodes(stats).assertCountEquals(1)
        compose.onNode(stats).performClick().assertIsSelected()
        val settings = hasContentDescription("设置") and buttonRole()
        compose.waitUntil(15_000) { compose.onAllNodes(settings).fetchSemanticsNodes().size == 1 }
        compose.onNode(settings).performClick()
        compose.onNodeWithTag("settings.recovery.review").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("recovery.review.screen").assertIsDisplayed()
    }

    private fun openDisclosureAndPicker(phase: String) {
        check(phase in setOf("GOOD", "CANCEL", "DENIED"))
        compose.onNodeWithTag("recovery.review.list").performScrollToNode(hasTestTag("recovery.review.export"))
        compose.onNodeWithTag("recovery.review.export").assertIsEnabled().performClick()
        compose.onNodeWithTag("recovery.export.screen").assertIsDisplayed()
        compose.onNodeWithTag("recovery.export.list").performScrollToNode(hasTestTag("recovery.export.privacy"))
        compose.onNodeWithTag("recovery.export.privacy").assertIsDisplayed().assert(hasText("未加密、未脱敏", substring = true))
        compose.onNodeWithTag("recovery.export.list").performScrollToNode(hasTestTag("recovery.export.restore"))
        compose.onNodeWithTag("recovery.export.restore").assertIsDisplayed().assert(hasText("目前不支持导入或恢复", substring = true))
        compose.onNodeWithTag("recovery.export.list").performScrollToNode(hasTestTag("recovery.export.choose"))
        marker(phase + "_DISCLOSURE")
        compose.onNodeWithTag("recovery.export.choose").assertIsEnabled().performClick()
        waitFor { device.currentPackageName == pickerPackage }
        checkFilename()
        marker(phase + "_PICKER_VISIBLE")
    }

    private fun waitFor(predicate: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 15_000L
        while (SystemClock.elapsedRealtime() < end) {
            if (predicate()) return
            SystemClock.sleep(200)
        }
        error("qa_system_picker_timeout")
    }

    private fun requirePickerActivity() {
        check(device.currentPackageName == pickerPackage)
        // Exact owned API34 emulator only. Observe resumed component; no
        // command output or other application information is retained/emitted.
        val dump = ParcelFileDescriptor.AutoCloseInputStream(
            inst.uiAutomation.executeShellCommand("dumpsys activity activities")
        ).use { input ->
            val sink = ByteArrayOutputStream()
            val chunk = ByteArray(4096)
            while (true) {
                val n = input.read(chunk)
                if (n == -1) break
                check(n in 1..chunk.size && sink.size() + n <= 256 * 1024)
                sink.write(chunk, 0, n)
            }
            sink.toString("UTF-8")
        }
        val resumed = dump.lineSequence().filter {
            Regex("(?:mResumedActivity|topResumedActivity)\\s*[:=]").containsMatchIn(it)
        }.toList()
        val activity = pickerComponent.substringAfter('/')
        val forms = if (activity.startsWith(pickerPackage + "."))
            listOf(pickerComponent, pickerPackage + "/" + activity.removePrefix(pickerPackage))
            else listOf(pickerComponent)
        val exact = Regex("(?<!\\S)(?:" + forms.joinToString("|") { Regex.escape(it) } + ")(?=\\s|\\}|$)")
        check(resumed.isNotEmpty() && resumed.all { exact.containsMatchIn(it) }) { "qa_picker_component" }
    }

    private fun select(query: BySelector): List<UiObject2> {
        requirePickerActivity()
        return device.findObjects(query)
    }

    private fun scopedClickable(node: UiObject2): UiObject2 {
        val labelBounds = node.visibleBounds
        var parent: UiObject2? = node
        for (i in 0..3) {
            val current = parent ?: break
            check(current.applicationPackage == pickerPackage)
            if (current.isClickable) {
                check(current.isEnabled && current.visibleBounds.contains(labelBounds) &&
                    current.visibleBounds.height() < device.displayHeight / 2)
                return current
            }
            parent = current.parent
        }
        error("qa_no_owned_clickable")
    }

    private fun click(query: BySelector) {
        waitFor { device.currentPackageName == pickerPackage && device.findObjects(query).size == 1 }
        val first = scopedClickable(select(query).single()).visibleBounds
        val second = scopedClickable(select(query).single())
        check(first == second.visibleBounds)
        requirePickerActivity()
        second.click()
    }

    private fun checkFilename() {
        val filename = By.pkg(pickerPackage).clazz("android.widget.EditText").text(RECOVERY_DOCUMENT_FILENAME)
        waitFor { device.currentPackageName == pickerPackage && device.findObjects(filename).size == 1 }
        check(select(filename).single().isEnabled)
    }

    private fun closeDrawerIfOpen() {
        val open = By.pkg(pickerPackage).desc("Show roots")
        val closed = By.pkg(pickerPackage).desc("Hide roots")
        waitFor { device.currentPackageName == pickerPackage &&
            device.findObjects(open).size + device.findObjects(closed).size == 1 }
        if (select(closed).size == 1) click(closed)
        waitFor { device.currentPackageName == pickerPackage && device.findObjects(open).size == 1 }
    }

    private fun saveToRoot(title: String, phase: String) {
        check((title == QA_GOOD_TITLE && phase == "GOOD") || (title == QA_DENIED_TITLE && phase == "DENIED"))
        closeDrawerIfOpen()
        click(By.pkg(pickerPackage).desc("Show roots"))
        waitFor { device.currentPackageName == pickerPackage &&
            device.findObjects(By.pkg(pickerPackage).desc("Hide roots")).size == 1 }
        click(By.pkg(pickerPackage).text(title))
        waitFor { device.currentPackageName == pickerPackage &&
            device.findObjects(By.pkg(pickerPackage).desc("Show roots")).size == 1 &&
            device.findObjects(By.pkg(pickerPackage).text(title)).size == 1 }
        checkFilename()
        val normal = By.pkg(pickerPackage).clazz("android.widget.Button").text("Save")
        val caps = By.pkg(pickerPackage).clazz("android.widget.Button").text("SAVE")
        waitFor { device.currentPackageName == pickerPackage &&
            device.findObjects(normal).size + device.findObjects(caps).size == 1 }
        check(select(By.pkg(pickerPackage).text(title)).size == 1)
        marker(phase + "_ROOT_READY")
        click(if (select(normal).size == 1) normal else caps)
        waitFor { device.currentPackageName == context.packageName }
        marker(phase + "_PICKER_RETURN")
    }

    private fun cancelPicker() {
        closeDrawerIfOpen()
        checkFilename()
        requirePickerActivity()
        check(device.pressBack())
        waitFor { device.currentPackageName == context.packageName }
        marker("CANCEL_PICKER_RETURN")
    }

    private fun resultContains(text: String) {
        // Lazy result may be below the disclosure. Poll only the owned list
        // and fixed terminal tag; never infer success from picker return.
        compose.waitUntil(25_000) {
            try {
                compose.onNodeWithTag("recovery.export.list").performScrollToNode(hasTestTag("recovery.export.result"))
                true
            } catch (_: AssertionError) { false }
        }
        compose.onNodeWithTag("recovery.export.result").assertIsDisplayed().assert(hasText(text, substring = true))
    }

    private fun returnToReview() {
        compose.onNodeWithTag("recovery.export.close").assertIsDisplayed().performClick()
        compose.onNodeWithTag("recovery.review.screen").assertIsDisplayed()
    }

    private fun uri(docId: String): Uri {
        check(docId == QA_GOOD_DOC || docId == QA_DENIED_DOC)
        return DocumentsContract.buildDocumentUri(QA_AUTHORITY, docId)
    }

    private fun counts(docId: String): List<Int> {
        val columns = arrayOf(QA_CREATES, QA_WRITES, QA_READS, QA_READ_OK)
        return checkNotNull(context.contentResolver.query(uri(docId), columns, null, null, null)).use { c ->
            check(c.columnNames.contentEquals(columns) && c.moveToFirst())
            columns.indices.map { i -> check(!c.isNull(i)); c.getInt(i) }.also { check(!c.moveToNext()) }
        }
    }

    private fun readExactGood(): ByteArray {
        val input = checkNotNull(context.contentResolver.openInputStream(uri(QA_GOOD_DOC)))
        return input.use {
            val sink = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val n = it.read(chunk)
                if (n == -1) break
                check(n in 1..chunk.size && sink.size() + n <= RecoveryWire.MAX_BYTES)
                sink.write(chunk, 0, n)
            }
            sink.toByteArray()
        }
    }

    @Test fun actualSystemPickerExportCancelAndDeniedReadPreserveAllSyntheticData() {
        marker("TEST_BODY_ENTER")
        requireFresh()
        marker("SEED_BEGIN")
        val db = AppDatabase.get(context)
        seed(db)
        marker("SEED_COMPLETE")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            compose.waitUntil(20_000) {
                vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable &&
                    vm.settings.value.currentVersion == "1.4.1" && vm.inventory.value.allowsRestockAfterExpiry &&
                    I18n.lang == Lang.ZH
            }
            marker("ACTIVITY_READY")
            val baseline = snapshot(db)
            val basePrefs = prefs()
            val expectedFixture = RecoveryQaFixture.model()
            val expectedSource = expectedFixture.encode()
            fun unchanged() {
                check(snapshot(db) == baseline) { "qa_source_changed" }
                check(prefs() == basePrefs) { "qa_preferences_changed" }
                // Strict capture also reads raw UTF-8 text as BLOBs. Direct
                // Cursor string observations alone may miss an embedded NUL
                // suffix change; require the full known fixture bytes as well.
                val recaptured = runBlocking {
                    RecoveryCapture(db).capture(expectedFixture.appVersion, expectedFixture.createdAt)
                }
                check(recaptured.contentEquals(expectedSource)) { "qa_source_canonical_changed" }
            }
            unchanged()
            marker("BASELINE")
            openRecovery()
            marker("RECOVERY_ROUTE")
            openDisclosureAndPicker("GOOD")
            val lower = System.currentTimeMillis()
            saveToRoot(QA_GOOD_TITLE, "GOOD")
            resultContains("已写入并完成本次回读校验")
            val upper = System.currentTimeMillis()
            check(counts(QA_GOOD_DOC) == listOf(1,1,1,1)) { "qa_good_counts" }
            val raw = readExactGood()
            check(counts(QA_GOOD_DOC) == listOf(1,1,2,2)) { "qa_independent_read_count" }
            val decoded = RecoverySnapshotDecoderV1.decode(raw)
            val expected = RecoveryQaFixture.model().copy(createdAt = decoded.createdAt, appVersion = "1.4.1")
            check(decoded.createdAt in lower..upper && decoded == expected &&
                raw.contentEquals(expected.encode())) { "qa_document_exact_mismatch" }
            compose.onNodeWithTag("recovery.export.result").assert(hasText(raw.size.toString() + " 字节", substring = true))
            unchanged()
            marker("GOOD_DOCUMENT_EXACT")
            returnToReview()

            openDisclosureAndPicker("CANCEL")
            cancelPicker()
            resultContains("已取消")
            check(counts(QA_GOOD_DOC) == listOf(1,1,2,2)) { "qa_cancel_writes" }
            unchanged()
            marker("PICKER_CANCEL_NO_WRITE")
            returnToReview()

            openDisclosureAndPicker("DENIED")
            saveToRoot(QA_DENIED_TITLE, "DENIED")
            resultContains("无法确认导出完整性")
            check(counts(QA_DENIED_DOC) == listOf(1,1,1,0)) { "qa_denied_counts" }
            unchanged()
            marker("DENIED_READ_UNVERIFIED")
            returnToReview()
            compose.onNodeWithTag("recovery.review.screen").assertIsDisplayed()
            check(counts(QA_GOOD_DOC) == listOf(1,1,2,2) && counts(QA_DENIED_DOC) == listOf(1,1,1,0))
            unchanged()
            marker("SOURCE_PREFS_UNCHANGED")
        }
    }
}
