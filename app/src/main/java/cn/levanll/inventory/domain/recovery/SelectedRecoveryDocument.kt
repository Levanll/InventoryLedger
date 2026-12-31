package cn.levanll.inventory.domain.recovery

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import cn.levanll.inventory.data.db.AppDatabase
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.io.OutputStream

/** Exact selected URI-grant checks. The same closure observes both modes afresh.
 * A point-in-time result does not prove that a later open will succeed.
 */
internal class RecoveryUriGrant(private val read: () -> Boolean, private val write: () -> Boolean) {
    private var state = 0

    fun current(): Boolean = try {
        val canRead = read()
        val canWrite = write()
        canRead && canWrite
    } catch (_: Exception) { false }

    // Every phase is one shot. Denial consumes the entire selected witness.
    @Synchronized fun claim(): Boolean {
        if (state != 0) return false
        state = -2 // No reentrant check may claim while a live check is in progress.
        if (!current()) { state = -1; return false }
        state = 1
        return true
    }

    @Synchronized private fun advance(previous: Int, next: Int) {
        check(state == previous) { "recovery_document_used" }
        state = -2
        if (!current()) {
            state = -1
            error("recovery_document_grant")
        }
        state = next
    }

    fun beforeCapture() = advance(1, 2)
    fun beforeWrite() = advance(2, 3)
    fun beforeReadback() = advance(3, 4)
}

/**
 * Production SAF adapter for a fresh URI returned from the caller's explicit
 * ACTION_CREATE_DOCUMENT result. Never pass a previously remembered URI or
 * invoke it implicitly. Document ownership/consent and one-shot callback
 * admission remain the UI caller's responsibility.
 *
 * A provider may offer cloud storage and implement "wt" differently. The
 * separate writer checks exact immediate readback, not confidentiality,
 * durable persistence, future availability or safe restoration.
 */
internal class SelectedRecoveryDocument private constructor(
    private val resolver: ContentResolver,
    private val uri: Uri,
    private val grant: RecoveryUriGrant
) : RecoveryDocumentTarget {
    // One selected callback, one capture, one output and one readback.
    internal fun hasCurrentGrant(): Boolean = grant.current()
    internal fun claim(): Boolean = grant.claim()
    internal fun admitCapture() = grant.beforeCapture()

    override fun openForWrite(): OutputStream? {
        grant.beforeWrite()
        return resolver.openOutputStream(uri, "wt")
    }

    override fun openForReadback(): InputStream? {
        grant.beforeReadback()
        return resolver.openInputStream(uri)
    }

    companion object {
        fun fromCreateDocument(context: Context, uri: Uri, resultFlags: Int): SelectedRecoveryDocument? {
            val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
            val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            if ((resultFlags and (read or write)) != (read or write) ||
                uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrEmpty() ||
                DocumentsContract.isTreeUri(uri) || !DocumentsContract.isDocumentUri(context, uri)
            ) return null
            val app = context.applicationContext
            val pid = Process.myPid()
            val uid = Process.myUid()
            if (pid <= 0 || uid <= 0) return null
            // checkUriPermission observes explicit grant(s), not provider-wide
            // access. Recheck the exact selected URI before every new boundary.
            fun granted(mode: Int): Boolean =
                app.checkUriPermission(uri, pid, uid, mode) == PackageManager.PERMISSION_GRANTED
            val witness = RecoveryUriGrant({ granted(read) }, { granted(write) })
            return if (witness.current()) SelectedRecoveryDocument(app.contentResolver, uri, witness) else null
        }
    }
}

/** Only an already-open database, the explicit version and selected document are accepted. */
internal class RecoveryDocumentExport(private val db: AppDatabase) {
    suspend fun export(
        appVersion: String,
        selectedDocument: SelectedRecoveryDocument
    ): RecoveryDocumentWriteResult {
        currentCoroutineContext().ensureActive()
        if (!selectedDocument.claim()) return RecoveryDocumentWriteResult.DestinationUnverified
        return writeRecoveryDocument({
            currentCoroutineContext().ensureActive()
            check(selectedDocument.hasCurrentGrant()) { "recovery_document_grant" }
            currentCoroutineContext().ensureActive()
            RecoveryCapture(db).capture(appVersion, beforeFirstRead = selectedDocument::admitCapture)
        }, selectedDocument)
    }
}
