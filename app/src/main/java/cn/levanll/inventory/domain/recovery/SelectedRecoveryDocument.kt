package cn.levanll.inventory.domain.recovery

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import cn.levanll.inventory.data.db.AppDatabase
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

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
    private val uri: Uri
) : RecoveryDocumentTarget {
    // Claim one callback even if capture later fails. Each provider handle is
    // requested at most once; never let a delayed callback replay a write.
    private val state = AtomicInteger(0)
    internal fun claim(): Boolean = state.compareAndSet(0, 1)

    override fun openForWrite(): OutputStream? {
        check(state.compareAndSet(1, 2)) { "recovery_document_used" }
        return resolver.openOutputStream(uri, "wt")
    }

    override fun openForReadback(): InputStream? {
        check(state.compareAndSet(2, 3)) { "recovery_document_used" }
        return resolver.openInputStream(uri)
    }

    companion object {
        fun fromCreateDocument(context: Context, uri: Uri): SelectedRecoveryDocument? {
            if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrEmpty() ||
                !DocumentsContract.isDocumentUri(context, uri)
            ) return null
            return SelectedRecoveryDocument(context.contentResolver, uri)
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
        return writeRecoveryDocument({ RecoveryCapture(db).capture(appVersion) }, selectedDocument)
    }
}
