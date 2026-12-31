package cn.levanll.inventory.qa

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal const val SAF_AUTH = "cn.levanll.inventory.test.qa.recovery.docs"
internal const val SAF_CONTROL = "cn.levanll.inventory.test.qa.recovery.control"
internal const val SAF_ROOT = "qa-root"
internal const val SAF_TITLE = "Inventory QA Vault"
internal const val SAF_NAME = "InventoryLedger-recovery-qa.json"
internal const val SAF_MIME = "application/json"
private const val ROOT_DOC = "qa-root-document"
private const val TARGET = "cn.levanll.inventory"

/** Test APK only; both providers operate in a distinct, owned test process. */
private object Vault {
    val lock = Any()
    var generation = 0
    var scenario = "NORMAL"
    var doc: String? = null
    var file: File? = null
    var writes = 0
    var reads = 0
    var entered = false
    var drained = true
    var release = CountDownLatch(0)
    var partialDone = CountDownLatch(0)

    fun documentUri(): Uri = DocumentsContract.buildDocumentUri(SAF_AUTH, checkNotNull(doc))
}

class RecoveryQaDocumentsProvider : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cols = projection ?: arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_TITLE, Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_MIME_TYPES, Root.COLUMN_AVAILABLE_BYTES)
        return MatrixCursor(cols).apply {
            addRow(cols.map {
                when (it) {
                    Root.COLUMN_ROOT_ID -> SAF_ROOT
                    Root.COLUMN_DOCUMENT_ID -> ROOT_DOC
                    Root.COLUMN_TITLE -> SAF_TITLE
                    Root.COLUMN_ICON -> android.R.drawable.ic_menu_save
                    Root.COLUMN_FLAGS -> Root.FLAG_SUPPORTS_CREATE or Root.FLAG_LOCAL_ONLY
                    Root.COLUMN_MIME_TYPES -> SAF_MIME
                    Root.COLUMN_AVAILABLE_BYTES -> 16L * 1024L * 1024L
                    else -> null
                }
            }.toTypedArray())
        }
    }

    private fun row(id: String, projection: Array<out String>?): MatrixCursor {
        val cols = projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        return MatrixCursor(cols).apply {
            val root = id == ROOT_DOC
            synchronized(Vault.lock) {
                if (!root && id != Vault.doc) throw FileNotFoundException("qa document")
                addRow(cols.map {
                    when (it) {
                        Document.COLUMN_DOCUMENT_ID -> id
                        Document.COLUMN_DISPLAY_NAME -> if (root) SAF_TITLE else SAF_NAME
                        Document.COLUMN_MIME_TYPE -> if (root) Document.MIME_TYPE_DIR else SAF_MIME
                        Document.COLUMN_FLAGS -> if (root) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE
                        Document.COLUMN_SIZE -> if (root) null else Vault.file?.length()
                        Document.COLUMN_LAST_MODIFIED -> if (root) null else Vault.file?.lastModified()?.takeIf { it > 0L }
                        else -> null
                    }
                }.toTypedArray())
            }
        }
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        row(documentId, projection)

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        if (parentDocumentId != ROOT_DOC) throw FileNotFoundException("qa parent")
        synchronized(Vault.lock) {
            val id = Vault.doc
            if (id != null) return row(id, projection)
        }
        return MatrixCursor(projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED))
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        if (parentDocumentId != ROOT_DOC || mimeType != SAF_MIME || displayName != SAF_NAME)
            throw FileNotFoundException("qa create")
        synchronized(Vault.lock) {
            check(Vault.generation > 0 && Vault.doc == null && Vault.drained)
            val id = "qa-doc-" + Vault.generation
            val file = File(checkNotNull(context).cacheDir, id)
            check(file.createNewFile())
            Vault.doc = id
            Vault.file = file
            return id
        }
    }

    override fun openDocument(documentId: String, mode: String, signal: android.os.CancellationSignal?): ParcelFileDescriptor {
        val file: File
        var block: CountDownLatch? = null
        var partial: CountDownLatch? = null
        var pipeOutput = false
        synchronized(Vault.lock) {
            if (documentId != Vault.doc) throw FileNotFoundException("qa open")
            file = checkNotNull(Vault.file)
            when (mode) {
                "w", "wt" -> {
                    Vault.writes++
                    check(Vault.writes == 1)
                    if (Vault.scenario == "PARTIAL_WRITE") {
                        pipeOutput = true
                        partial = Vault.partialDone
                    }
                    if (Vault.scenario == "BLOCK_OPEN") {
                        Vault.entered = true
                        Vault.drained = false
                        block = Vault.release
                    }
                }
                "r" -> {
                    Vault.reads++
                    if (Vault.scenario == "PARTIAL_WRITE") partial = Vault.partialDone
                    // Deliberately corrupt the immediate verification stream,
                    // after the output handle was closed. Only synthetic data.
                    if (Vault.scenario == "TRUNCATED_READBACK" && Vault.reads == 1) {
                        check(file.delete() && file.createNewFile())
                    }
                }
                else -> throw FileNotFoundException("qa mode")
            }
        }
        if (pipeOutput) {
            val pipe = ParcelFileDescriptor.createReliablePipe()
            val done = checkNotNull(partial)
            // Persist only a synthetic initial prefix then close the reader.
            // The caller may observe write failure or subsequent mismatch;
            // neither is a verified document. Readback waits for exact drain.
            Thread {
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(pipe[0]).use { input ->
                        val buffer = ByteArray(32)
                        val count = input.read(buffer)
                        if (count > 0) file.outputStream().use { it.write(buffer, 0, count) }
                    }
                } finally { done.countDown() }
            }.start()
            return pipe[1]
        }
        if (partial != null && !checkNotNull(partial).await(30, TimeUnit.SECONDS))
            throw FileNotFoundException("qa partial drain timeout")
        if (block != null) {
            try {
                if (!checkNotNull(block).await(30, TimeUnit.SECONDS))
                    throw FileNotFoundException("qa block timeout")
            } finally {
                synchronized(Vault.lock) { Vault.drained = true }
            }
        }
        val flags = if (mode == "r") ParcelFileDescriptor.MODE_READ_ONLY else
            ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
        return ParcelFileDescriptor.open(file, flags)
    }
}

/** Explicit QA-only controls, not a product provider or production trust seam. */
class RecoveryQaControlProvider : ContentProvider() {
    override fun onCreate(): Boolean = true
    private fun admitted() {
        val c = checkNotNull(context) { "QA_RESET_CONTEXT" }
        check(c.packageName == "cn.levanll.inventory.test") { "QA_RESET_CONTEXT_PACKAGE" }
        val uid = c.packageManager.getPackageUid(TARGET, 0)
        val app = c.packageManager.getApplicationInfo(TARGET, 0)
        check(uid != Process.myUid()) { "QA_RESET_DISTINCT_UID" }
        check(Binder.getCallingUid() == uid) { "QA_RESET_CALLER_UID" }
        check((app.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) { "QA_RESET_TARGET_DEBUG" }
    }
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        admitted()
        check(extras == null) { "QA_RESET_EXTRAS" }
        synchronized(Vault.lock) {
            when (method) {
                "reset" -> {
                    check(arg in setOf("NORMAL", "TRUNCATED_READBACK", "BLOCK_OPEN", "PARTIAL_WRITE")) { "QA_RESET_SCENARIO" }
                    check(Vault.drained) { "QA_RESET_DRAINED" }
                    check(Vault.partialDone.count == 0L) { "QA_RESET_PARTIAL" }
                    Vault.file?.let { check(it.delete()) { "QA_RESET_FILE_DELETE" } }
                    Vault.generation++
                    Vault.scenario = checkNotNull(arg)
                    Vault.doc = null
                    Vault.file = null
                    Vault.writes = 0
                    Vault.reads = 0
                    Vault.entered = false
                    Vault.release = CountDownLatch(if (arg == "BLOCK_OPEN") 1 else 0)
                    Vault.partialDone = CountDownLatch(if (arg == "PARTIAL_WRITE") 1 else 0)
                }
                "revokeRead", "revokeWrite" -> {
                    check(arg == null)
                    checkNotNull(context).revokeUriPermission(Vault.documentUri(),
                        if (method == "revokeRead") Intent.FLAG_GRANT_READ_URI_PERMISSION
                        else Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
                "release" -> {
                    check(arg == null && Vault.scenario == "BLOCK_OPEN" && Vault.entered)
                    Vault.release.countDown()
                }
                "state" -> check(arg == null)
                else -> error("qa control")
            }
            return Bundle().apply {
                putInt("uid", Process.myUid())
                putInt("writes", Vault.writes)
                putInt("reads", Vault.reads)
                putBoolean("entered", Vault.entered)
                putBoolean("drained", Vault.drained && Vault.partialDone.count == 0L)
                putLong("length", Vault.file?.length() ?: -1)
                putInt("generation", Vault.generation)
            }
        }
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = error("qa control")
    override fun getType(uri: Uri): String? = error("qa control")
    override fun insert(uri: Uri, values: ContentValues?): Uri? = error("qa control")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("qa control")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("qa control")
}
