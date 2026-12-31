package cn.levanll.inventory.qa

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.RecoverySaveInstallGate
import cn.levanll.inventory.domain.recovery.*
import cn.levanll.inventory.ui.RecoverySaveAdmission
import cn.levanll.inventory.ui.RecoverySaveDrainGate
import kotlinx.coroutines.*
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

/**
 * Actual Android 14 SAF adapter/capture/writer acceptance with a distinct UID
 * synthetic provider. The debug-only harness is not the production Settings
 * screen, does not admit the production updater, and never opens inventory.db.
 */
class RecoverySafProviderTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val controlUri = Uri.parse("content://"+SAF_CONTROL)
    private val RW = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val appVersion = "1.4.7"
    private val stagePrefix = "QA_RECOVERY_SAF_STAGE="

    private fun phase(name: String) {
        inst.sendStatus(2, Bundle().apply { putString("qa_recovery_saf_stage", name) })
    }
    private fun checkAdmission() {
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            ctx.packageName == "cn.levanll.inventory" &&
            inst.context.packageName == "cn.levanll.inventory.test" &&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            !ctx.getDatabasePath("inventory.db").exists())
    }

    private fun disposableDb(): AppDatabase =
        Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
            .also { it.openHelper.writableDatabase }

    private fun control(method: String, arg: String? = null): Bundle {
        val b = checkNotNull(ctx.contentResolver.call(controlUri, method, arg, null))
        check(b.getInt("uid", -1) > 0 && b.getInt("uid") != Process.myUid())
        check(b.getInt("generation", -1) > 0)
        return b
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 25000
        do {
            if (predicate()) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < until)
        error(label)
    }

    private fun nodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            check(depth < 50 && out.size < 1500)
            out.add(n)
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        return out
    }

    private fun pickerAction(cancel: Boolean) {
        // A test-only initial root reduces unrelated picker navigation. Still
        // require genuine current DocumentsUI and our exact provider title.
        await("DOCUMENTS_UI") {
            val root = inst.uiAutomation.rootInActiveWindow ?: return@await false
            val pkg = root.packageName?.toString()
            if (pkg !in setOf("com.android.documentsui", "com.google.android.documentsui")) return@await false
            val list = nodes(root)
            try {
                val title = list.filter { it.packageName?.toString() == pkg &&
                    it.isVisibleToUser && it.text?.toString() == SAF_TITLE }
                if (title.isEmpty()) return@await false
                if (cancel) {
                    check(inst.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                    return@await true
                }
                val save = list.filter { it.packageName?.toString() == pkg &&
                    it.isVisibleToUser && it.isEnabled && it.isClickable &&
                    it.text?.toString() in setOf("Save", "SAVE") }
                if (save.isEmpty()) return@await false
                check(save.size == 1)
                check(save.single().performAction(AccessibilityNodeInfo.ACTION_CLICK))
                true
            } finally {
                @Suppress("DEPRECATION")
                list.asReversed().forEach { it.recycle() }
            }
        }
    }

    private data class Visit(val activity: RecoverySafPickerHarness, val uri: Uri?, val selected: SelectedRecoveryDocument?)

    private fun choose(scenario: String, cancel: Boolean = false): Visit {
        val initial = control("reset", scenario)
        check(initial.getInt("writes")==0 && initial.getInt("reads")==0 && initial.getLong("length")==-1L)
        val a = inst.startActivitySync(Intent(ctx, RecoverySafPickerHarness::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as RecoverySafPickerHarness
        try {
            inst.runOnMainSync { check(a.chooseButton.performClick()) }
            pickerAction(cancel)
            await("PICKER_RESULT") { a.picked != null }
            val picked = checkNotNull(a.picked)
            check(!a.saveRequested)
            check(control("state").getInt("writes")==0 && control("state").getInt("reads")==0)
            if (cancel) {
                check(picked.code == Activity.RESULT_CANCELED && picked.data?.data == null)
                return Visit(a, null, null)
            }
            check(picked.code == Activity.RESULT_OK)
            val data = checkNotNull(picked.data)
            val uri = checkNotNull(data.data)
            check(uri.scheme=="content" && uri.authority==SAF_AUTH &&
                DocumentsContract.isDocumentUri(ctx,uri) && !DocumentsContract.isTreeUri(uri) &&
                (data.flags and RW)==RW)
            check(granted(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) &&
                granted(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            // Explicitly reject missing either result flag even when the actual
            // selected URI has both live grants.
            check(SelectedRecoveryDocument.fromCreateDocument(ctx,uri, data.flags and
                Intent.FLAG_GRANT_READ_URI_PERMISSION)==null)
            check(SelectedRecoveryDocument.fromCreateDocument(ctx,uri, data.flags and
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==null)
            val selected=checkNotNull(SelectedRecoveryDocument.fromCreateDocument(ctx,uri,data.flags))
            check(selected.hasCurrentGrant())
            return Visit(a,uri,selected)
        } catch (e: Throwable) {
            inst.runOnMainSync { a.finish() }
            throw e
        }
    }

    private fun granted(uri: Uri, mode: Int) =
        ctx.checkUriPermission(uri,Process.myPid(),Process.myUid(),mode)==PackageManager.PERMISSION_GRANTED

    private fun save(v: Visit) {
        check(!v.activity.saveRequested)
        inst.runOnMainSync { check(v.activity.saveButton.performClick()) }
        check(v.activity.saveRequested)
    }

    private fun close(v: Visit) { inst.runOnMainSync { v.activity.finish() }; inst.waitForIdleSync() }

    private fun digest(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun readBounded(uri: Uri, limit: Int): ByteArray {
        check(limit in 1..8*1024*1024)
        val input = checkNotNull(ctx.contentResolver.openInputStream(uri))
        return input.use { stream ->
            val out = java.io.ByteArrayOutputStream()
            val scratch = ByteArray(8192)
            while (out.size() <= limit) {
                val n = stream.read(scratch,0,minOf(scratch.size,limit+1-out.size()))
                if (n==-1) break
                check(n>0)
                out.write(scratch,0,n)
            }
            check(out.size() == limit)
            out.toByteArray()
        }
    }

    private suspend fun structural(db: AppDatabase): List<String?> = db.withTransaction {
        val sql=db.openHelper.readableDatabase
        val result=ArrayList<String?>()
        for (query in listOf("PRAGMA user_version", "SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY type,name",
            "SELECT name,seq FROM sqlite_sequence ORDER BY name")) {
            sql.query(query).use { c ->
                while(c.moveToNext()) for(i in 0 until c.columnCount) result.add(if(c.isNull(i)) null else c.getString(i))
            }
        }
        result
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


    @Test fun actualPickerGrantAndRecoverySaveMatrix() = runBlocking(Dispatchers.IO) {
        phase("ADMISSION")
        checkAdmission()
        val db=disposableDb()
        val prefs=ctx.getSharedPreferences("i18n",Context.MODE_PRIVATE)
        check(prefs.edit().putString("lang","en").commit())
        val expectedPrefs=prefs.all.toMap()
        try {
            db.withTransaction { seed(db.openHelper.writableDatabase) }
            val capture=RecoveryCapture(db)
            val fixture=synthetic()
            val before=capture.capture(fixture.appVersion,fixture.createdAt)
            val structure=structural(db)
            assertArrayEquals(fixture.encode(),before)
            suspend fun unchanged() {
                assertArrayEquals(before,capture.capture(fixture.appVersion,fixture.createdAt))
                assertEquals(structure,structural(db))
                assertEquals(expectedPrefs,prefs.all.toMap())
                assertFalse(ctx.getDatabasePath("inventory.db").exists())
            }

            phase("CANCEL_PICKER")
            val canceled=choose("NORMAL",cancel=true)
            try { check(control("state").getLong("length")==-1L) } finally { close(canceled) }
            unchanged()

            phase("SUCCESS_PICKER")
            val success=choose("NORMAL")
            try {
                phase("SUCCESS_SAVE")
                save(success)
                val selected=checkNotNull(success.selected)
                val export=RecoveryDocumentExport(db)
                val verified=export.export(appVersion,selected) as RecoveryDocumentWriteResult.Verified
                val state=control("state")
                check(state.getInt("writes")==1 && state.getInt("reads")==1 &&
                    state.getLong("length")==verified.byteCount.toLong())
                // This second independent test read is outside production writer;
                // first exact one write / one readback was already witnessed.
                val bytes=readBounded(checkNotNull(success.uri),verified.byteCount)
                val decoded=RecoverySnapshotDecoderV1.decode(bytes)
                assertArrayEquals(fixture.copy(createdAt=decoded.createdAt, appVersion=appVersion).encode(),bytes)
                assertEquals(verified.sha256,digest(bytes))
                check(verified.preflight.blockers.isNotEmpty())
                assertEquals(RecoveryDocumentWriteResult.DestinationUnverified,export.export(appVersion,selected))
                check(control("state").getInt("writes")==1 && control("state").getInt("reads")==2)
                bytes.fill(0)
            } finally { close(success) }
            unchanged()
            phase("SUCCESS_TYPED")

            for ((method,flag,label) in listOf(Triple("revokeRead",Intent.FLAG_GRANT_READ_URI_PERMISSION,"REVOKE_READ"),
                Triple("revokeWrite",Intent.FLAG_GRANT_WRITE_URI_PERMISSION,"REVOKE_WRITE"))) {
                phase(label)
                val v=choose("NORMAL")
                try {
                    control(method)
                    await("REVOKED") { !granted(checkNotNull(v.uri),flag) }
                    val other = if (flag == Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION else Intent.FLAG_GRANT_READ_URI_PERMISSION
                    check(granted(checkNotNull(v.uri),other))
                    save(v)
                    val selected=checkNotNull(v.selected)
                    check(!selected.hasCurrentGrant())
                    val exporter=RecoveryDocumentExport(db)
                    assertEquals(RecoveryDocumentWriteResult.DestinationUnverified,exporter.export(appVersion,selected))
                    assertEquals(RecoveryDocumentWriteResult.DestinationUnverified,exporter.export(appVersion,selected))
                    check(control("state").getInt("writes")==0 && control("state").getInt("reads")==0)
                } finally { close(v) }
                unchanged()
            }

            phase("REVOKE_QUEUED_ROOM")
            val queued=choose("NORMAL")
            try {
                save(queued)
                coroutineScope {
                    val held=CompletableDeferred<Unit>()
                    val release=CompletableDeferred<Unit>()
                    val queueHolder=async { db.withTransaction {
                        held.complete(Unit); withTimeout(15000){ release.await() }
                    } }
                    try {
                        withTimeout(10000){ held.await() }
                        val selected=checkNotNull(queued.selected)
                        val task=async(start=CoroutineStart.UNDISPATCHED) { RecoveryDocumentExport(db).export(appVersion,selected) }
                        check(!task.isCompleted)
                        control("revokeRead")
                        await("QUEUE_REVOKED") { !granted(checkNotNull(queued.uri),Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        check(granted(checkNotNull(queued.uri),Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
                        release.complete(Unit)
                        assertEquals(RecoveryDocumentWriteResult.CaptureUnavailable,withTimeout(15000){task.await()})
                        check(control("state").getInt("writes")==0 && control("state").getInt("reads")==0)
                    } finally { release.complete(Unit); queueHolder.await() }
                }
            } finally { close(queued) }
            unchanged()

            for (label in listOf("TRUNCATED_READBACK","PARTIAL_WRITE")) {
                phase(label)
                val v=choose(label)
                try {
                    save(v)
                    val selected=checkNotNull(v.selected)
                    val exporter=RecoveryDocumentExport(db)
                    assertEquals(RecoveryDocumentWriteResult.DestinationUnverified,exporter.export(appVersion,selected))
                    await("PARTIAL_DRAIN"){control("state").getBoolean("drained")}
                    val result=control("state")
                    check(result.getInt("writes")==1 && result.getInt("reads") in 0..1)
                    if (label=="TRUNCATED_READBACK") check(result.getInt("reads")==1 && result.getLong("length")==0L)
                    else check(result.getLong("length") in 0L..32L)
                    assertEquals(RecoveryDocumentWriteResult.DestinationUnverified,exporter.export(appVersion,selected))
                    check(control("state").getInt("writes")==1)
                } finally { close(v) }
                unchanged()
            }

            phase("BLOCKED_DRAIN")
            val blocked=choose("BLOCK_OPEN")
            try {
                save(blocked)
                val selected=checkNotNull(blocked.selected)
                val gate=RecoverySaveInstallGate()
                val owner=RecoverySaveAdmission<SelectedRecoveryDocument>(RecoverySaveDrainGate(gate))
                val permit=withContext(Dispatchers.Main) {
                    val picking=checkNotNull(owner.begin(owner.phase){true})
                    check(owner.returned(picking,selected){true})
                    checkNotNull(owner.reserve(owner.phase,{true}){it.hasCurrentGrant()})
                }
                coroutineScope {
                    val job=launch(Dispatchers.IO,start=CoroutineStart.LAZY) { RecoveryDocumentExport(db).export(appVersion,permit.value) }
                    job.invokeOnCompletion { owner.drained(permit) }
                    job.start()
                    try {
                        await("OPEN_BLOCKED"){control("state").getBoolean("entered")}
                        check(!control("state").getBoolean("drained"))
                        withContext(Dispatchers.Main){owner.preempt()}
                        job.cancel()
                        // Physical Binder call has not returned. No second Save
                        // and no installer preparation token can be admitted.
                        check(!job.isCompleted && gate.trySave()==null && gate.tryInstall()==null)
                    } finally {
                        if (control("state").getBoolean("entered")) control("release")
                        withTimeout(20000){job.join()}
                    }
                    check(control("state").getBoolean("drained"))
                    val install=checkNotNull(gate.tryInstall())
                    check(gate.trySave()==null && gate.releaseInstallAfterKnownDrain(install))
                    val token=checkNotNull(gate.trySave());check(gate.releaseSaveAfterDrain(token))
                }
                check(control("state").getInt("writes")==1)
            } finally { close(blocked) }
            unchanged()
            check(ctx.contentResolver.persistedUriPermissions.isEmpty())
            phase("MATRIX_DONE")
        } finally { db.close() }
    }
}
