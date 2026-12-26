package cn.levanll.inventory.qa

import android.content.Context
import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Build
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException

internal const val QA_AUTHORITY = "cn.levanll.inventory.next.test.recovery.documents"
internal const val QA_GOOD_TITLE = "QA Recovery Good"
internal const val QA_DENIED_TITLE = "QA Recovery Denied"
internal const val QA_GOOD_DOC = "qa-good-document"
internal const val QA_DENIED_DOC = "qa-denied-document"
internal const val QA_CREATES = "qa_creates"
internal const val QA_WRITES = "qa_writes"
internal const val QA_READS = "qa_reads"
internal const val QA_READ_OK = "qa_read_ok"
private const val NAME = "inventoryledger-recovery-v1.json"

internal fun exactQaDevice(context: Context, packageName: String): Boolean =
    context.packageName == packageName &&
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
        Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
        Build.MODEL == "sdk_gphone64_x86_64" &&
        Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"

/**
 * Test APK-private local DocumentsProvider. Only fixed synthetic IDs and fresh
 * files, no arbitrary path, network, target app DB, or real user file access.
 * The second root denies readback after one successful output request.
 */
class RecoveryQaDocumentsProvider : DocumentsProvider() {
    private val roots = listOf("qa-good-root", "qa-denied-root")
    private var ready = false

    override fun onCreate(): Boolean {
        ready = context?.let { exactQaDevice(it, "cn.levanll.inventory.next.test") } == true
        if (ready) discovery("started")
        return ready
    }

    private fun ownedContext(): Context {
        check(ready)
        return checkNotNull(context)
    }

    private fun id(root: String): String = when (root) {
        roots[0] -> QA_GOOD_DOC
        roots[1] -> QA_DENIED_DOC
        else -> throw FileNotFoundException("qa_root")
    }

    private fun title(root: String): String = when (root) {
        roots[0] -> QA_GOOD_TITLE
        roots[1] -> QA_DENIED_TITLE
        else -> throw FileNotFoundException("qa_root")
    }

    private fun file(docId: String): File {
        val name = when (docId) {
            QA_GOOD_DOC -> "good.json"
            QA_DENIED_DOC -> "denied.json"
            else -> throw FileNotFoundException("qa_doc")
        }
        val folder = ownedContext().getDir("qa-recovery-documents", Context.MODE_PRIVATE).canonicalFile
        return File(folder, name).also { check(it.canonicalFile.parentFile == folder) }
    }

    // Provider-private diagnostic counts only; no synthetic document bytes,
    // URI, caller identity, or provider operation detail stored here.
    private fun discovery(key: String) {
        check(key in setOf("started", "roots_requested", "roots_returned"))
        try {
            val state = ownedContext().getSharedPreferences("qa-recovery-discovery", Context.MODE_PRIVATE)
            val old = state.getInt(key, 0)
            if (old in 0..9999) state.edit().putInt(key, old + 1).commit()
        } catch (_: Exception) {
            // Optional diagnostic only; do not change root discovery results.
        }
    }

    private fun prefs() = ownedContext().getSharedPreferences("qa-recovery-receipts", Context.MODE_PRIVATE)
    private fun count(docId: String, key: String): Int = prefs().getInt(docId + ":" + key, 0)
    private fun increment(docId: String, key: String) {
        check(prefs().edit().putInt(docId + ":" + key, count(docId, key) + 1).commit())
    }

    private val rootColumns = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE,
        Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES, Root.COLUMN_AVAILABLE_BYTES, Root.COLUMN_ICON)
    private val docColumns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)

    @Synchronized
    override fun queryRoots(projection: Array<out String>?): Cursor {
        check(ready)
        discovery("roots_requested")
        val c = MatrixCursor(projection ?: rootColumns)
        for (root in roots) {
            val row = c.newRow()
            for (col in c.columnNames) row.add(when (col) {
                Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID -> root
                Root.COLUMN_TITLE -> title(root)
                Root.COLUMN_FLAGS -> Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_CREATE
                Root.COLUMN_MIME_TYPES -> "application/json"
                Root.COLUMN_AVAILABLE_BYTES -> 16L * 1024L * 1024L
                Root.COLUMN_ICON -> android.R.drawable.ic_menu_save
                else -> null
            })
        }
        discovery("roots_returned")
        return c
    }

    @Synchronized
    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: docColumns)
        append(c, documentId)
        return c
    }

    @Synchronized
    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?,
        sortOrder: String?): Cursor {
        val c = MatrixCursor(projection ?: docColumns)
        val child = id(parentDocumentId)
        if (file(child).exists()) append(c, child)
        return c
    }

    private fun append(c: MatrixCursor, docId: String) {
        check(ready)
        val isRoot = docId in roots
        val f = if (isRoot) null else file(docId).also {
            if (!it.isFile) throw FileNotFoundException("qa_missing")
        }
        val row = c.newRow()
        for (col in c.columnNames) row.add(when (col) {
            Document.COLUMN_DOCUMENT_ID -> docId
            Document.COLUMN_DISPLAY_NAME -> if (isRoot) title(docId) else NAME
            Document.COLUMN_MIME_TYPE -> if (isRoot) Document.MIME_TYPE_DIR else "application/json"
            Document.COLUMN_FLAGS -> if (isRoot) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE
            Document.COLUMN_SIZE -> f?.length()
            Document.COLUMN_LAST_MODIFIED -> f?.lastModified()
            QA_CREATES, QA_WRITES, QA_READS, QA_READ_OK -> if (isRoot) null else count(docId, col)
            else -> null
        })
    }

    @Synchronized
    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        if (mimeType != "application/json" || displayName != NAME) throw FileNotFoundException("qa_name")
        val doc = id(parentDocumentId)
        check(count(doc, QA_CREATES) == 0)
        check(file(doc).createNewFile())
        increment(doc, QA_CREATES)
        return doc
    }

    @Synchronized
    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val f = file(documentId)
        if (!f.isFile || count(documentId, QA_CREATES) != 1) throw FileNotFoundException("qa_missing")
        signal?.throwIfCanceled()
        return when (mode) {
            "w", "wt" -> {
                check(count(documentId, QA_WRITES) == 0)
                ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_WRITE_ONLY or
                    ParcelFileDescriptor.MODE_TRUNCATE).also { increment(documentId, QA_WRITES) }
            }
            "r" -> {
                increment(documentId, QA_READS)
                if (documentId == QA_DENIED_DOC) throw FileNotFoundException("qa_denied_read")
                check(count(documentId, QA_WRITES) == 1 && count(documentId, QA_READ_OK) < 2)
                ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).also {
                    increment(documentId, QA_READ_OK)
                }
            }
            else -> throw FileNotFoundException("qa_mode")
        }
    }
}
