package cn.levanll.inventory

import android.content.Context
import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.os.Build
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.db.SeedData
import cn.levanll.inventory.domain.recovery.RecoveryBarcodeMemoRow
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.recovery.RecoveryCategoryRow
import cn.levanll.inventory.domain.recovery.RecoveryCategoryRuleRow
import cn.levanll.inventory.domain.recovery.RecoveryDocumentTarget
import cn.levanll.inventory.domain.recovery.RecoveryDocumentWriteResult
import cn.levanll.inventory.domain.recovery.RecoveryFormMemoRow
import cn.levanll.inventory.domain.recovery.RecoveryItemRow
import cn.levanll.inventory.domain.recovery.RecoveryPreflightFinding
import cn.levanll.inventory.domain.recovery.RecoverySequences
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import cn.levanll.inventory.domain.recovery.RecoverySnapshotV1
import cn.levanll.inventory.domain.recovery.RecoveryStockRecordRow
import cn.levanll.inventory.domain.recovery.writeRecoveryDocument
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.CountDialogState
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.recoveryReviewAllowed
import cn.levanll.inventory.ui.recoverySaveUpdaterReady
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Two disjoint synthetic QA methods. Actual original debug denial only;
 * the local stream test does not launch an app, SAF, provider or restore,
 * and never calls the app Save entry point or changes updater trust. */
class RecoverySaveStageAActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val at = 1760000000000L
    private val version = "synthetic-recovery-save-qa"

    private fun admitted(): Context {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("disposableEmulator") == "true" &&
            args.getString("recoverySaveQaOnly") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        return context
    }
    private fun count(sql: SupportSQLiteDatabase, query: String): Long = sql.query(query).use {
        check(it.moveToFirst() && it.getType(0) == Cursor.FIELD_TYPE_INTEGER)
        it.getLong(0).also { _ -> check(!it.moveToNext()) }
    }
    private fun item(id: Long, name: String, quantity: Double, deleted: Long?, image: String?) =
        RecoveryItemRow(id, name, "QA fixture", "件", "QA-BARCODE-$id",
            10002L, quantity, 0.0, image, "QA hidden note 注释\n$id", false, null, null, at, at, deleted)
    private fun record(id: Long, item: Long, type: String, before: Double, after: Double, revertedBy: Long? = null) =
        RecoveryStockRecordRow(id, item, type, after-before, before, after, null, null,
            "QA synthetic history", revertedBy, at)

    private fun fixture(direct: Boolean): RecoverySnapshotV1 = RecoverySnapshotV1(
        createdAt = at, appVersion = version,
        sequences = RecoverySequences(10009L, 10109L, 10209L, 10309L, 10409L),
        categories = listOf(
            RecoveryCategoryRow(10001L, "QA recovery root", null, 1, "user", null, 10000, at),
            RecoveryCategoryRow(10002L, "QA recovery leaf", 10001L, 2, "user", null, 1, at)),
        items = listOf(
            item(10101L, "QA synthetic 茶", 2.5, null, if (direct) "content://qa.synthetic/opaque" else null),
            item(10102L, "QA synthetic zero", 0.0, null, null),
            item(10103L, "QA synthetic removed", 1.0, at, null)),
        records = listOf(
            record(10201L, 10101L, "IN", 0.0, 1.0, 10202L),
            record(10202L, 10101L, "OUT", 1.0, 0.0),
            record(10203L, 10101L, "ADJUST", 0.0, 2.5),
            record(10204L, 10103L, "IN", 0.0, 1.0)),
        rules = listOf(RecoveryCategoryRuleRow(10301L, "qa_recovery_token", 10002L, 1.0, "learned", 1, at)),
        memos = if (direct) listOf(
            RecoveryFormMemoRow("last_category_id", "99999", at),
            RecoveryFormMemoRow("seed_version", "2", at)) else emptyList(),
        barcodes = listOf(RecoveryBarcodeMemoRow(10401L, "QA-MEMO-10401", "QA synthetic 茶", null,
            "QA fixture", 10002L, 1, "local", at))
    )

    private fun seed(sql: SupportSQLiteDatabase, model: RecoverySnapshotV1, direct: Boolean) {
        check(count(sql, "SELECT COUNT(*) FROM item") == 0L && count(sql, "SELECT COUNT(*) FROM stock_record") == 0L)
        check(count(sql, "SELECT COUNT(*) FROM category WHERE id BETWEEN 10001 AND 10002") == 0L)
        check(count(sql, "SELECT COUNT(*) FROM category_rule WHERE id=10301 OR token='qa_recovery_token'") == 0L)
        check(count(sql, "SELECT COUNT(*) FROM barcode_memo WHERE id=10401 OR barcode='QA-MEMO-10401'") == 0L)
        for (r in model.categories) sql.execSQL(
            "INSERT INTO category (id,name,parent_id,depth,source,icon,sort,created_at) VALUES (?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(r.id,r.name,r.parentId,r.depth,r.source,r.icon,r.sort,r.createdAt))
        for (r in model.items) sql.execSQL(
            "INSERT INTO item (id,name,spec,unit,barcode,category_id,quantity,low_threshold,image_uri,note,expiry_enabled,production_date,shelf_life_days,created_at,updated_at,deleted_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(r.id,r.name,r.spec,r.unit,r.barcode,r.categoryId,r.quantity,r.lowThreshold,r.imageUri,r.note,
                if(r.expiryEnabled) 1 else 0,r.productionDate,r.shelfLifeDays,r.createdAt,r.updatedAt,r.deletedAt))
        // Revert link is assigned only after the referenced synthetic row exists.
        for (r in model.records) sql.execSQL(
            "INSERT INTO stock_record (id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(r.id,r.itemId,r.type,r.delta,r.beforeQty,r.afterQty,r.batchId,r.reason,r.note,null,r.createdAt))
        for (r in model.records) if (r.revertedBy != null) sql.execSQL("UPDATE stock_record SET reverted_by=? WHERE id=?", arrayOf(r.revertedBy,r.id))
        for (r in model.rules) sql.execSQL(
            "INSERT INTO category_rule (id,token,category_id,weight,source,hit_count,updated_at) VALUES (?,?,?,?,?,?,?)",
            arrayOf<Any?>(r.id,r.token,r.categoryId,r.weight,r.source,r.hitCount,r.updatedAt))
        for (r in model.memos) sql.execSQL("INSERT INTO form_memo (key,value,updated_at) VALUES (?,?,?)",
            arrayOf<Any?>(r.key,r.value,r.updatedAt))
        for (r in model.barcodes) sql.execSQL(
            "INSERT INTO barcode_memo (id,barcode,name,brand,spec,category_id,hit_count,source,updated_at) VALUES (?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(r.id,r.barcode,r.name,r.brand,r.spec,r.categoryId,r.hitCount,r.source,r.updatedAt))
        // Only independent in-memory fixture; explicitly exercise five logical
        // high-water gaps. For real debug UI keep seed data's actual sequences.
        if (direct) {
            val seq = model.sequences
            for ((table, value) in listOf("category" to seq.category, "item" to seq.item,
                "stock_record" to seq.stockRecord, "category_rule" to seq.categoryRule, "barcode_memo" to seq.barcodeMemo)) {
                sql.execSQL("UPDATE sqlite_sequence SET seq=? WHERE name=?",arrayOf<Any?>(value,table))
            }
        }
    }
    private suspend fun schema(db: AppDatabase): List<List<String?>> = db.withTransaction {
        val sql = db.openHelper.readableDatabase
        check(count(sql, "PRAGMA user_version") == 4L)
        sql.query("SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY type,name").use { c ->
            val out = ArrayList<List<String?>>()
            check(c.columnCount == 4)
            while (c.moveToNext()) {
                check(out.size < 256)
                out.add((0..3).map { i -> if (c.isNull(i)) null else {
                    check(c.getType(i) == Cursor.FIELD_TYPE_STRING)
                    c.getString(i).also { check(it.length <= 16384) }
                } })
            }
            out
        }
    }
    private fun prefs(context: Context): Map<String, Map<String, Any?>> {
        val appDir = File(context.applicationInfo.dataDir).canonicalFile
        val dir = File(appDir, "shared_prefs")
        if (!dir.exists()) return emptyMap()
        check(dir.isDirectory && dir.canonicalFile == dir.absoluteFile)
        val files = checkNotNull(dir.listFiles())
        check(files.size <= 24)
        return files.sortedBy { it.name }.associate { f ->
            check(f.isFile && f.canonicalFile == f.absoluteFile && f.length() <= 262144 &&
                f.name.matches(Regex("[A-Za-z0-9_.-]+\\.xml")))
            f.name to context.getSharedPreferences(f.name.removeSuffix(".xml"), Context.MODE_PRIVATE).all.mapValues { (_, v) ->
                when (v) {
                    is Boolean, is Int, is Long, is String -> v
                    is Float -> listOf("float", v.toRawBits())
                    is Set<*> -> v.map { check(it is String); it }.toSet()
                    else -> error("unsupported synthetic preference type")
                }
            }
        }
    }
    private data class Witness(val recovery: ByteArray, val schema: List<List<String?>>, val prefs: Map<String, Map<String, Any?>>)
    private fun snapshot(db: AppDatabase, context: Context): Witness = runBlocking(Dispatchers.IO) {
        Witness(RecoveryCapture(db).capture(version, at), schema(db), prefs(context))
    }
    private fun same(before: Witness, after: Witness) {
        assertTrue("logical recovery bytes changed", before.recovery.contentEquals(after.recovery))
        assertTrue("schema changed", before.schema == after.schema)
        assertTrue("typed preferences changed", before.prefs == after.prefs)
    }

    @Test fun realUntrustedOriginalDebugRecoverySaveRemainsDisabledAndReadOnly() {
        val context = admitted()
        check(!context.getDatabasePath("inventory.db").exists())
        val db = AppDatabase.get(context)
        runBlocking(Dispatchers.IO) {
            SeedData.ensureSeeded(db)
            db.withTransaction { seed(db.openHelper.writableDatabase, fixture(false), false) }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            fun actuallyDenied(): Boolean {
                val u = vm.originalUpdater.state.value
                return u.loaded && !u.busy && !u.channelReady && u.observed?.trusted == false &&
                    !recoverySaveUpdaterReady(u) && recoveryReviewAllowed(
                        vm.settings.value, vm.download.value, vm.inventory.value.allowsRestockAfterExpiry,
                        vm.physicalCountDialog.value === CountDialogState.Closed)
            }
            compose.waitUntil(15000) {
                vm.inventory.value.ownsVisibleRows && !vm.inventory.value.loading &&
                    vm.inventory.value.items.any { it.id == 10101L } &&
                    actuallyDenied() && I18n.lang == Lang.ZH
            }
            val before = snapshot(db, context)
            fun tag(value: String) = compose.onNodeWithTag(value)
            fun waitTag(value: String) {
                compose.waitUntil(15000) { compose.onAllNodesWithTag(value).fetchSemanticsNodes().size == 1 }
            }
            fun disclosure(part: String) {
                tag("recovery.save.list").performScrollToNode(hasText(part, substring = true))
                compose.onNodeWithText(part, substring = true).assertIsDisplayed()
            }
            fun denied() {
                waitTag("recovery.save.screen")
                compose.waitUntil(15000) { actuallyDenied() }
                tag("recovery.save.choose").assertIsDisplayed().assertIsNotEnabled()
                tag("recovery.save.write").assertDoesNotExist()
                tag("recovery.save.receipt").assertDoesNotExist()
                disclosure("文件未加密")
                disclosure("最多 8 MiB")
                disclosure("选完文件后还需明确点击保存")
                disclosure("目前不支持恢复")
                disclosure("此就绪检查不代表互联网可达性")
                tag("recovery.save.choose").assertIsNotEnabled()
                scenario.onActivity { check(it.lifecycle.currentState == Lifecycle.State.RESUMED) }
            }
            val stats = hasText("统计") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            compose.onNode(stats).performClick()
            val settings = hasContentDescription("设置") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
            compose.waitUntil(15000) { compose.onAllNodes(settings).fetchSemanticsNodes().size == 1 }
            compose.onNode(settings).performClick()
            tag("settings.recovery.save").assertExists().performScrollTo().assertIsDisplayed().performClick()
            denied()
            same(before, snapshot(db, context))
            // Real lifecycle only; no external activity or disabled button launch.
            scenario.moveToState(Lifecycle.State.STARTED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            denied()
            tag("recovery.save.close").assertIsDisplayed().performClick()
            waitTag("settings.recovery.save")
            tag("settings.recovery.save").performScrollTo().performClick()
            denied()
            tag("recovery.save.close").performClick()
            waitTag("settings.recovery.save")
            same(before, snapshot(db, context))
        }
    }

    private fun privatePin(file: File): StructStat {
        check(file.canonicalFile == file.absoluteFile)
        val st = Os.lstat(file.path)
        check(OsConstants.S_ISREG(st.st_mode) && st.st_uid == Process.myUid() &&
            st.st_nlink == 1L && (st.st_mode and 0x3f) == 0)
        return st
    }
    private fun samePin(a: StructStat, b: StructStat) = a.st_dev == b.st_dev && a.st_ino == b.st_ino &&
        a.st_uid == b.st_uid && b.st_nlink == 1L && OsConstants.S_ISREG(b.st_mode) && (b.st_mode and 0x3f) == 0

    private fun digest(raw: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(raw).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    @Test fun actualSyntheticRoomRecoveryCaptureAndLocalStreamWriterWithoutSaf() = runBlocking(Dispatchers.IO) {
        val context = admitted()
        // Separate from the actual debug UI DB and independent of updater trust.
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            db.openHelper.writableDatabase
            val model = fixture(true)
            db.withTransaction { seed(db.openHelper.writableDatabase, model, true) }
            val expected = model.encode()
            check(expected.size in 1..65536)
            val capture = RecoveryCapture(db)
            val before = capture.capture(version, at)
            assertTrue("literal fixture encoding differs", expected.contentEquals(before))
            val beforeSchema = schema(db)
            val beforePrefs = prefs(context)

            // Exclusive private test-generated file; never a URI, provider or external storage.
            val cache = context.cacheDir.canonicalFile
            check(cache.isDirectory && cache.parentFile == File(context.applicationInfo.dataDir).canonicalFile)
            val cachePin = Os.lstat(cache.path)
            fun cacheOwned(): Boolean {
                val current = Os.lstat(cache.path)
                return cache.canonicalFile == cache && OsConstants.S_ISDIR(current.st_mode) &&
                    current.st_uid == Process.myUid() && current.st_dev == cachePin.st_dev && current.st_ino == cachePin.st_ino
            }
            check(cacheOwned())
            val file = File.createTempFile("qa-recovery-stream-", ".json", cache)
            val pin = privatePin(file)
            check(cacheOwned() && file.parentFile == cache && pin.st_size == 0L)
            val uncertainClose = AtomicBoolean(false)
            try {
                val opensOut = AtomicInteger()
                val closesOut = AtomicInteger()
                val opensIn = AtomicInteger()
                val closesIn = AtomicInteger()
                // One exact FD owner. Os.open cannot follow a final symlink
                // or block waiting on a substituted FIFO. No create/truncate.
                // Check actual descriptor AND freshly resolved path before I/O.
                // The custom streams below use unbuffered Os.read/Os.write:
                // no FileInputStream/OutputStream descriptor-ownership ambiguity.
                fun closeOnce(fd: FileDescriptor) {
                    try { Os.close(fd) }
                    catch (t: Throwable) { uncertainClose.set(true); throw t }
                }
                fun closeFailed(fd: FileDescriptor, primary: Throwable): Nothing {
                    try { closeOnce(fd) }
                    catch (closure: Throwable) { primary.addSuppressed(closure) }
                    throw primary
                }
                fun openOwned(write: Boolean, size: Long): FileDescriptor {
                    check(cacheOwned())
                    val prior = privatePin(file)
                    check(samePin(pin, prior) && prior.st_size == size)
                    val mode = if (write) (OsConstants.O_WRONLY or OsConstants.O_APPEND) else OsConstants.O_RDONLY
                    val fd = Os.open(file.path, mode or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or
                        OsConstants.O_CLOEXEC, 0)
                    try {
                        val st = Os.fstat(fd)
                        check(samePin(pin, st) && st.st_size == size && cacheOwned())
                        val path = privatePin(file)
                        check(samePin(pin, path) && path.st_size == size)
                        return fd
                    } catch (t: Throwable) { closeFailed(fd, t) }
                }
                fun ownedOutput(onClosed: () -> Unit): OutputStream {
                    val fd = openOwned(true, 0L)
                    try {
                        return object : OutputStream() {
                            private var closed = false
                            override fun write(b: Int) { write(byteArrayOf(b.toByte()), 0, 1) }
                            override fun write(b: ByteArray, off: Int, len: Int) {
                                check(!closed && off >= 0 && len in 0..65536 && off <= b.size-len)
                                var written = 0
                                while (written < len) {
                                    val n = Os.write(fd,b,off+written,len-written)
                                    check(n in 1..(len-written))
                                    written += n
                                }
                            }
                            override fun flush() { check(!closed) } // Already unbuffered, no durability claim.
                            @Synchronized override fun close() {
                                if (closed) return
                                closed = true
                                closeOnce(fd) // One attempt; never retry an uncertain close.
                                onClosed()
                            }
                        }
                    } catch (t: Throwable) { closeFailed(fd, t) }
                }
                fun ownedInput(size: Long, onClosed: () -> Unit): InputStream {
                    val fd = openOwned(false, size)
                    try {
                        return object : InputStream() {
                            private var closed = false
                            override fun read(): Int {
                                val b = ByteArray(1)
                                return if (read(b,0,1) == -1) -1 else (b[0].toInt() and 0xff)
                            }
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                check(!closed && off >= 0 && len in 0..65536 && off <= b.size-len)
                                if (len == 0) return 0
                                val n = Os.read(fd,b,off,len)
                                check(n in 0..len)
                                return if (n == 0) -1 else n
                            }
                            @Synchronized override fun close() {
                                if (closed) return
                                closed = true
                                closeOnce(fd) // One attempt; never retry an uncertain close.
                                onClosed()
                            }
                        }
                    } catch (t: Throwable) { closeFailed(fd, t) }
                }
                val target = object : RecoveryDocumentTarget {
                    override fun openForWrite(): OutputStream {
                        check(opensOut.incrementAndGet() == 1 && opensIn.get() == 0)
                        return ownedOutput { check(closesOut.incrementAndGet() == 1) }
                    }
                    override fun openForReadback(): InputStream {
                        check(opensIn.incrementAndGet() == 1 && closesOut.get() == 1)
                        return ownedInput(expected.size.toLong()) { check(closesIn.incrementAndGet() == 1) }
                    }
                }
                val callbacks = AtomicInteger()
                val result = writeRecoveryDocument({ capture.capture(version, at) {
                    check(callbacks.incrementAndGet() == 1 && opensOut.get() == 0 && opensIn.get() == 0)
                } }, target) as RecoveryDocumentWriteResult.Verified
                check(callbacks.get() == 1 && opensOut.get() == 1 && closesOut.get() == 1 &&
                    opensIn.get() == 1 && closesIn.get() == 1)
                assertEquals(expected.size, result.byteCount)
                assertTrue("literal document digest differs", digest(expected) == result.sha256)
                assertTrue("literal preflight blocker differs", result.preflight.blockers ==
                    mapOf(RecoveryPreflightFinding.FUTURE_CATEGORY_BINDING_LAST_MEMO to 1))
                assertTrue("literal preflight warnings differ", result.preflight.warnings ==
                    mapOf(RecoveryPreflightFinding.STALE_LAST_CATEGORY to 1, RecoveryPreflightFinding.OPAQUE_IMAGE_URI to 1))
                check(cacheOwned() && samePin(pin, privatePin(file)) && file.length() == expected.size.toLong())
                val independentCloses = AtomicInteger()
                val readBack = ownedInput(expected.size.toLong()) { check(independentCloses.incrementAndGet() == 1) }.use { input ->
                    val buffer = ByteArray(expected.size)
                    var offset = 0
                    while (offset < buffer.size) {
                        val n = input.read(buffer, offset, buffer.size-offset)
                        check(n > 0); offset += n
                    }
                    check(input.read() == -1)
                    buffer
                }
                check(independentCloses.get() == 1 && cacheOwned() && samePin(pin, privatePin(file)) && file.length() == expected.size.toLong())
                assertTrue("independent exact local file differs", expected.contentEquals(readBack))
                assertTrue("decoded literal rows differ", model == RecoverySnapshotDecoderV1.decode(readBack))
                assertTrue("logical rows changed during direct writer", before.contentEquals(capture.capture(version, at)))
                assertTrue("schema changed during direct writer", beforeSchema == schema(db))
            } finally {
                // No removal of any path except this exact owned generated file.
                check(!uncertainClose.get() && cacheOwned() && samePin(pin, privatePin(file)) && file.delete() && !file.exists())
            }

            assertTrue("typed preferences changed during private-file fixture", beforePrefs == prefs(context))

            // Actual Room queued capture, with either a synthetic denial BEFORE
            // first logical read or cancellation while queued. No SAF or grants.
            for (cancel in listOf(false, true)) coroutineScope {
                val held = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val callback = AtomicInteger()
                val opens = AtomicInteger()
                val target = object : RecoveryDocumentTarget {
                    override fun openForWrite(): OutputStream? { opens.incrementAndGet(); return null }
                    override fun openForReadback(): InputStream? { opens.incrementAndGet(); return null }
                }
                val holder = async {
                    db.withTransaction {
                        held.complete(Unit)
                        withTimeout(10000) { release.await() }
                    }
                }
                try {
                    withTimeout(10000) { held.await() }
                    val queued = async(start = CoroutineStart.UNDISPATCHED) {
                        writeRecoveryDocument({ capture.capture(version, at) {
                            callback.incrementAndGet()
                            error("synthetic_first_read_denial")
                        } }, target)
                    }
                    assertFalse(queued.isCompleted)
                    assertEquals(0, callback.get())
                    assertEquals(0, opens.get())
                    // Cancellation is requested before releasing the owned writer.
                    if (cancel) queued.cancel()
                    release.complete(Unit)
                    withTimeout(10000) {
                        if (cancel) {
                            queued.cancelAndJoin()
                            assertTrue(queued.isCancelled)
                        } else assertSame(RecoveryDocumentWriteResult.CaptureUnavailable, queued.await())
                        holder.await()
                    }
                    assertEquals(if (cancel) 0 else 1, callback.get())
                    assertEquals(0, opens.get())
                } finally { release.complete(Unit) }
            }
            assertTrue("logical rows changed in queued fixture", before.contentEquals(capture.capture(version, at)))
            assertTrue("schema changed in queued fixture", beforeSchema == schema(db))
            assertTrue("typed preferences changed in queued fixture", beforePrefs == prefs(context))
        } finally { db.close() }
    }
}
