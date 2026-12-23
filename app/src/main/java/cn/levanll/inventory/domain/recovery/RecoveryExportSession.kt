package cn.levanll.inventory.domain.recovery

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

internal enum class ExportPhase {
    IDLE, PREPARING, READY, PICKER, WRITING, VERIFIED,
    CANCELLED, PREPARE_FAILED, PICKER_FAILED, REFUSED, UNVERIFIED
}

internal data class ExportSnapshotState(
    val phase: ExportPhase = ExportPhase.IDLE,
    val bytes: Int = 0
)

internal enum class ExportWriteResult { VERIFIED, REFUSED, UNVERIFIED }

/**
 * Saveable picker metadata only. Each request gets its own registry key and
 * callback captures this immutable owner, never the currently pending token.
 */
internal data class ExportPickerTicket(val owner: String, val issued: Boolean = false) {
    val registryKey: String get() = "inventory-recovery-export:$owner"
    fun save(): String = (if (issued) "1:" else "0:") + owner

    companion object {
        fun restore(saved: String?): ExportPickerTicket? {
            if (saved == null || saved.length != 38 || saved[1] != ':' ||
                saved[0] !in listOf('0', '1')) return null
            val owner = saved.substring(2)
            val canonical = try { UUID.fromString(owner).toString() } catch (_: IllegalArgumentException) {
                return null
            }
            if (canonical != owner) return null
            return ExportPickerTicket(owner, saved[0] == '1')
        }

        /** A late/duplicate A callback cannot clear pending B. */
        fun complete(saved: String?, owner: String): String? =
            if (restore(saved)?.owner == owner) null else saved
    }
}

/** Main-thread owned session; token deliberately not saved with private snapshot bytes. */
internal class RecoveryExportSession {
    private val mutableState = MutableStateFlow(ExportSnapshotState())
    val state: StateFlow<ExportSnapshotState> = mutableState.asStateFlow()
    private var token: String? = null
    private var draft: ByteArray? = null

    fun start(): String? {
        if (state.value.phase in setOf(ExportPhase.PREPARING, ExportPhase.READY,
                ExportPhase.PICKER, ExportPhase.WRITING)) return null
        val next = UUID.randomUUID().toString()
        token = next
        draft = null
        mutableState.value = ExportSnapshotState(ExportPhase.PREPARING)
        return next
    }

    fun prepared(owner: String, bytes: ByteArray) {
        if (!owns(owner, ExportPhase.PREPARING)) return
        if (bytes.isEmpty() || bytes.size > RecoveryWire.MAX_BYTES) {
            prepareFailed(owner)
            return
        }
        draft = bytes.copyOf() // Keep one bounded private owned draft; never expose to Compose.
        mutableState.value = ExportSnapshotState(ExportPhase.READY, bytes.size)
    }

    fun prepareFailed(owner: String) {
        if (owns(owner, ExportPhase.PREPARING)) end(ExportPhase.PREPARE_FAILED)
    }

    fun discard(): Boolean {
        if (state.value.phase !in setOf(ExportPhase.PREPARING, ExportPhase.READY)) return false
        end(ExportPhase.CANCELLED)
        return true
    }

    fun beginPicker(): String? {
        val owner = token ?: return null
        if (!owns(owner, ExportPhase.READY) || draft == null) return null
        mutableState.value = ExportSnapshotState(ExportPhase.PICKER, draft?.size ?: return null)
        return owner
    }

    fun ownsPicker(owner: String): Boolean = owns(owner, ExportPhase.PICKER)

    fun pickerFailed(owner: String) {
        if (owns(owner, ExportPhase.PICKER)) end(ExportPhase.PICKER_FAILED)
    }

    /** A stale/duplicate/cancelled picker result cannot transfer another draft. */
    fun destination(owner: String, chosen: Boolean): ByteArray? {
        if (!owns(owner, ExportPhase.PICKER)) return null
        if (!chosen) {
            end(ExportPhase.CANCELLED)
            return null
        }
        val bytes = draft ?: run {
            end(ExportPhase.PICKER_FAILED)
            return null
        }
        draft = null // Ownership moves once to the write coroutine.
        mutableState.value = ExportSnapshotState(ExportPhase.WRITING, bytes.size)
        return bytes
    }

    fun finished(owner: String, result: ExportWriteResult) {
        if (!owns(owner, ExportPhase.WRITING)) return
        val phase = when (result) {
            ExportWriteResult.VERIFIED -> ExportPhase.VERIFIED
            ExportWriteResult.REFUSED -> ExportPhase.REFUSED
            ExportWriteResult.UNVERIFIED -> ExportPhase.UNVERIFIED
        }
        end(phase)
    }

    fun clear() = end(ExportPhase.IDLE)

    private fun owns(owner: String, phase: ExportPhase) =
        token == owner && state.value.phase == phase

    private fun end(phase: ExportPhase) {
        token = null
        draft = null
        mutableState.value = ExportSnapshotState(phase)
    }
}

/** Only for a URI the user selected with CreateDocument. No deletion or extra access. */
internal interface ExportDocument {
    fun openRead(): InputStream?
    fun openWrite(): OutputStream?
}

/**
 * Trusted compliant SAF provider only. Unreadable/not empty => do not write.
 * Empty-document precheck is not atomic against concurrent provider mutation.
 * Closed-stream exact readback observes bytes then, not durable storage.
 * No removal of a possibly partial document; user owns the document.
 */
internal fun writeRecoverySnapshot(
    bytes: ByteArray, document: ExportDocument, checkActive: () -> Unit = {}
): ExportWriteResult {
    if (bytes.isEmpty() || bytes.size > RecoveryWire.MAX_BYTES) return ExportWriteResult.REFUSED
    var attempted = false
    return try {
        checkActive()
        val initial = document.openRead() ?: return ExportWriteResult.REFUSED
        initial.use { if (it.read() != -1) return ExportWriteResult.REFUSED }
        checkActive()
        attempted = true
        val output = document.openWrite() ?: return ExportWriteResult.UNVERIFIED
        output.use {
            var offset = 0
            while (offset < bytes.size) {
                checkActive()
                val n = minOf(8192, bytes.size - offset)
                it.write(bytes, offset, n)
                offset += n
            }
            checkActive()
            it.flush()
        }
        checkActive()
        val input = document.openRead() ?: return ExportWriteResult.UNVERIFIED
        input.use {
            val buffer = ByteArray(8192)
            var offset = 0
            while (offset < bytes.size) {
                checkActive()
                val n = it.read(buffer, 0, minOf(buffer.size, bytes.size - offset))
                if (n <= 0 || n > minOf(buffer.size, bytes.size - offset)) {
                    return ExportWriteResult.UNVERIFIED
                }
                for (i in 0 until n) {
                    if (buffer[i] != bytes[offset + i]) return ExportWriteResult.UNVERIFIED
                }
                offset += n
            }
            checkActive()
            if (it.read() != -1) return ExportWriteResult.UNVERIFIED
        }
        checkActive()
        ExportWriteResult.VERIFIED
    } catch (e: Exception) {
        // A provider may throw CancellationException even when the caller is
        // still active. Recheck true caller cancellation; otherwise classify
        // the provider failure conservatively instead of stranding WRITING.
        if (e is CancellationException) checkActive()
        if (attempted) ExportWriteResult.UNVERIFIED else ExportWriteResult.REFUSED
    }
}
