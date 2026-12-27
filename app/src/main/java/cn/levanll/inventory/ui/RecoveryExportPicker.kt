package cn.levanll.inventory.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import cn.levanll.inventory.domain.recovery.SelectedRecoveryDocument
import java.util.UUID

internal const val RECOVERY_DOCUMENT_FILENAME = "inventoryledger-recovery-v1.json"

internal class CreateRecoveryDocument : ActivityResultContracts.CreateDocument("application/json") {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
}

/** Require both current explicit URI grants; a grant is not provider authenticity. */
internal fun hasRecoveryReadWriteGrant(check: (Int) -> Int): Boolean =
    check(Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED &&
        check(Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED

internal fun prepareSelectedRecoveryDocument(context: Context, uri: Uri): SelectedRecoveryDocument? {
    if (uri.scheme != "content" || uri.authority.isNullOrEmpty()) return null
    if (!hasRecoveryReadWriteGrant {
            mode -> context.checkUriPermission(uri, Process.myPid(), Process.myUid(), mode)
        }) return null
    return SelectedRecoveryDocument.fromCreateDocument(context, uri)
}

/**
 * Fresh unsaved registry key per create request. A retired in-flight callback
 * keeps only a tombstone until dispatch or activity destroy, not route state.
 * AndroidX/framework can retain pending results; this app neither restores
 * authorization nor takes persistable URI permission.
 */
internal class RegistryRecoveryPicker(
    private val registry: ActivityResultRegistry?,
    private val lifecycle: Lifecycle
) : RecoveryPicker<Uri> {
    override fun register(result: (Uri?) -> Unit): RecoveryPickerHandle =
        Slot(checkNotNull(registry), lifecycle, result)

    private class Slot(
        registry: ActivityResultRegistry,
        private val lifecycle: Lifecycle,
        result: (Uri?) -> Unit
    ) : RecoveryPickerHandle {
        private var owner: ((Uri?) -> Unit)? = result
        private var launcher: ActivityResultLauncher<String>? = null
        private var launched = false
        private var delivered = false
        private var cleanupPosted = false
        private var destroyed = false
        private val handler = Handler(Looper.getMainLooper())
        private val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) {
                destroyed = true
                owner = null
                cleanup()
            }
        }

        init {
            check(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            lifecycle.addObserver(observer)
            try {
                val created = registry.register("inventory-recovery-" + UUID.randomUUID(), CreateRecoveryDocument()) { uri ->
                    if (!delivered) {
                        delivered = true
                        val callback = owner
                        owner = null
                        try { callback?.invoke(uri) } finally { postCleanup() }
                    }
                }
                if (destroyed) created.unregister() else launcher = created
            } catch (e: Exception) {
                owner = null
                lifecycle.removeObserver(observer)
                throw e
            }
        }

        override fun launch() {
            check(!destroyed && !launched && !delivered && owner != null &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            val owned = checkNotNull(launcher)
            launched = true
            try {
                owned.launch(RECOVERY_DOCUMENT_FILENAME)
            } catch (e: Exception) {
                owner = null
                launched = false
                postCleanup()
                throw e
            }
        }

        override fun retire() {
            owner = null
            if (!launched || delivered) postCleanup()
        }

        // Remove registration after the framework's dispatch returns, not
        // while ActivityResultRegistry still marks the callback in flight.
        private fun postCleanup() {
            if (cleanupPosted) return
            cleanupPosted = true
            handler.post { cleanup() }
        }

        private fun cleanup() {
            owner = null
            val old = launcher
            launcher = null
            lifecycle.removeObserver(observer)
            old?.unregister()
        }
    }
}
