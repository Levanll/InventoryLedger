package cn.levanll.inventory.ui

import cn.levanll.inventory.data.dao.ItemWithCategory
import cn.levanll.inventory.domain.CountApplyResult
import cn.levanll.inventory.domain.CountPreview
import cn.levanll.inventory.domain.CountPreviewResult
import cn.levanll.inventory.domain.CountRefusal
import cn.levanll.inventory.domain.parsePhysicalCountCents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive

/** Only visible identity and quantity, not notes, image or raw barcode. */
internal data class CountEntry(
    val id: Long, val name: String, val spec: String, val unit: String,
    val quantity: Double, val createdAt: Long, val updatedAt: Long, val expiryEnabled: Boolean,
    val categoryId: Long?, val expiryAt: Long?
) {
    fun matches(preview: CountPreview): Boolean {
        val i = preview.item
        return id == i.id && createdAt == i.createdAt && updatedAt == i.updatedAt &&
            name == i.name && spec == i.spec && unit == i.unit &&
            quantity == i.quantityCents / 100.0 && metadataMatches(preview)
    }

    fun metadataMatches(preview: CountPreview): Boolean = preview.item.let {
        categoryId == it.categoryId && expiryAt == it.expiryAt && expiryEnabled == it.expiryEnabled
    }

    companion object {
        fun from(row: ItemWithCategory) = CountEntry(
            row.id, row.name, row.spec, row.unit, row.quantity,
            row.createdAt, row.updatedAt, row.expiryEnabled, row.categoryId, row.expiryAt
        )
        fun from(preview: CountPreview) = preview.item.let {
            CountEntry(it.id, it.name, it.spec, it.unit, it.quantityCents / 100.0,
                it.createdAt, it.updatedAt, it.expiryEnabled, it.categoryId, it.expiryAt)
        }
    }
}

internal sealed interface CountDialogState {
    val owner: Long
    data object Closed : CountDialogState { override val owner = 0L }
    data class Loading(override val owner: Long, val entry: CountEntry) : CountDialogState
    data class Ready(
        override val owner: Long, val entry: CountEntry, val preview: CountPreview,
        val input: String = "", val tooLong: Boolean = false
    ) : CountDialogState {
        val countedCents: Long? get() = if (tooLong) null else parsePhysicalCountCents(input)
        val expiryIncrease: Boolean get() =
            entry.expiryEnabled && countedCents?.let { it > preview.item.quantityCents } == true
        val canConfirm: Boolean get() = countedCents != null && !expiryIncrease
    }
    data class Submitting(
        override val owner: Long, val entry: CountEntry, val targetCents: Long
    ) : CountDialogState
    data class Refused(
        override val owner: Long, val entry: CountEntry, val reason: CountRefusal,
        val previousCountCents: Long? = null, val metadataChanged: Boolean = false, val refreshStatus: CountRefreshStatus = CountRefreshStatus.REQUIRED
    ) : CountDialogState
    data class PreviewFailed(override val owner: Long, val entry: CountEntry) : CountDialogState
    data class Saved(
        override val owner: Long, val entry: CountEntry, val result: CountApplyResult.Saved,
        val refreshStatus: CountRefreshStatus = CountRefreshStatus.REQUIRED
    ) : CountDialogState
    data class NoChange(override val owner: Long, val entry: CountEntry) : CountDialogState
    data class Unknown(override val owner: Long, val entry: CountEntry,
        val refreshStatus: CountRefreshStatus = CountRefreshStatus.REQUIRED) : CountDialogState
}

internal enum class CountRefreshStatus { REQUIRED, PENDING, DONE, FAILED, SUPERSEDED }

/** Main-thread-owned dialog state. Read callbacks and submit callbacks are
 * bound to the immutable owner/state. Only explicit confirmation calls apply.
 * A cancelled caller after an authorized save may not know the outcome; never
 * auto-resubmit. The real service rechecks the ledger inside its transaction.
 */
internal class PhysicalCountUiController(
    private val scope: CoroutineScope,
    private val preview: suspend (Long) -> CountPreviewResult,
    private val apply: suspend (CountPreview, Long) -> CountApplyResult,
    private val refreshReadOnly: suspend (ownsPhase: () -> Boolean) -> CountRefreshStatus
) {
    private val _state = MutableStateFlow<CountDialogState>(CountDialogState.Closed)
    val state = _state.asStateFlow()
    private var generation = 0L

    fun open(entry: CountEntry) {
        if (!scope.isActive || _state.value != CountDialogState.Closed) return
        load(entry, verifyVisible = true)
    }

    private fun load(entry: CountEntry, verifyVisible: Boolean) {
        val loading = CountDialogState.Loading(++generation, entry)
        _state.value = loading
        scope.launch {
            val observation = try {
                preview(entry.id)
            } catch (e: CancellationException) {
                if (scope.isActive && _state.value === loading) _state.value =
                    CountDialogState.PreviewFailed(loading.owner, entry)
                throw e
            } catch (_: Exception) {
                if (_state.value === loading) _state.value =
                    CountDialogState.PreviewFailed(loading.owner, entry)
                return@launch
            }
            if (_state.value !== loading) return@launch
            _state.value = when (observation) {
                is CountPreviewResult.Refused -> CountDialogState.Refused(loading.owner, entry, observation.reason)
                is CountPreviewResult.Ready -> {
                    val actual = observation.preview
                    if (actual.item.id != entry.id || actual.item.createdAt != entry.createdAt) {
                        CountDialogState.Refused(loading.owner, entry, CountRefusal.MISSING)
                    } else if (!entry.metadataMatches(actual)) {
                        // The existing category or expiry changed even at the same timestamp.
                        // Do not adopt it invisibly. Refresh inventory and reopen instead.
                        CountDialogState.Refused(loading.owner, entry, CountRefusal.STALE, metadataChanged = true)
                    } else if (verifyVisible && !entry.matches(actual)) {
                        CountDialogState.Refused(loading.owner, entry, CountRefusal.STALE)
                    } else {
                        // A recheck deliberately starts with blank input against the
                        // visible freshly read identity; never reuses the entered count.
                        CountDialogState.Ready(loading.owner, CountEntry.from(actual), actual)
                    }
                }
            }
        }
    }

    fun recheck(expected: CountDialogState.Refused) {
        if (_state.value !== expected || expected.reason != CountRefusal.STALE || expected.metadataChanged) return
        load(expected.entry, verifyVisible = false)
    }

    fun edit(owner: Long, text: String) {
        val current = _state.value as? CountDialogState.Ready ?: return
        if (current.owner != owner) return
        // Reject the entire oversized paste; do not truncate it to a usable value.
        _state.value = if (text.length > 32) current.copy(input = "", tooLong = true)
        else current.copy(input = text, tooLong = false)
    }

    fun close(owner: Long) {
        val current = _state.value
        if (current.owner != owner || current is CountDialogState.Submitting) return
        _state.value = CountDialogState.Closed
    }

    fun refresh(expected: CountDialogState) {
        if (!scope.isActive || _state.value !== expected) return
        val pending = when (expected) {
            is CountDialogState.Saved -> {
                if (expected.refreshStatus == CountRefreshStatus.DONE || expected.refreshStatus == CountRefreshStatus.PENDING) return
                expected.copy(refreshStatus = CountRefreshStatus.PENDING)
            }
            is CountDialogState.Unknown -> {
                if (expected.refreshStatus == CountRefreshStatus.PENDING) return
                expected.copy(refreshStatus = CountRefreshStatus.PENDING)
            }
            is CountDialogState.Refused -> {
                if (!expected.metadataChanged || expected.refreshStatus == CountRefreshStatus.PENDING) return
                expected.copy(refreshStatus = CountRefreshStatus.PENDING)
            }
            else -> return
        }
        _state.value = pending
        scope.launch {
            fun publish(status: CountRefreshStatus) {
                if (_state.value !== pending) return
                _state.value = when (pending) {
                    is CountDialogState.Saved -> pending.copy(refreshStatus = status)
                    is CountDialogState.Unknown -> pending.copy(refreshStatus = status)
                    is CountDialogState.Refused -> pending.copy(refreshStatus = status)
                    else -> error("Invalid refresh state")
                }
            }
            try {
                publish(refreshReadOnly { scope.isActive && _state.value === pending })
            } catch (e: CancellationException) {
                if (scope.isActive) publish(CountRefreshStatus.FAILED)
                throw e
            } catch (_: Exception) {
                publish(CountRefreshStatus.FAILED)
            }
        }
    }

    fun confirm(expected: CountDialogState.Ready) {
        if (!scope.isActive || _state.value !== expected || !expected.canConfirm) return
        val target = expected.countedCents ?: return
        val pending = CountDialogState.Submitting(expected.owner, expected.entry, target)
        _state.value = pending
        scope.launch {
            val result = try {
                apply(expected.preview, target)
            } catch (e: CancellationException) {
                if (scope.isActive && _state.value === pending) {
                    val unknown = CountDialogState.Unknown(pending.owner, pending.entry)
                    _state.value = unknown
                    refresh(unknown)
                }
                throw e
            } catch (_: Exception) {
                if (_state.value === pending) {
                    val unknown = CountDialogState.Unknown(pending.owner, pending.entry)
                    _state.value = unknown
                    refresh(unknown)
                }
                return@launch
            }
            // No replacement or dismiss is permitted while this write is in flight.
            if (_state.value !== pending) return@launch
            when (result) {
                is CountApplyResult.Saved -> {
                    // Known committed result first; never turn refresh failure into
                    // a claim that the count failed or directly retry the write.
                    val saved = CountDialogState.Saved(pending.owner, pending.entry, result)
                    _state.value = saved
                    refresh(saved)
                }
                CountApplyResult.NoChange ->
                    _state.value = CountDialogState.NoChange(pending.owner, pending.entry)
                is CountApplyResult.Refused ->
                    _state.value = CountDialogState.Refused(pending.owner, pending.entry, result.reason, target)
            }
        }
    }
}

/** Read-only refresh stage guard shared by the actual VM and deterministic JVM
 * fixtures. A detached dialog may finish its already scheduled inventory read,
 * but it cannot start or publish Stats work or post a stale failure notice.
 */
internal suspend fun <T> refreshCountOwnedReads(
    isCurrent: () -> Boolean,
    readInventory: suspend () -> Boolean,
    readStats: suspend () -> T,
    publishStats: (T) -> Unit,
    onCurrentFailure: () -> Unit
): CountRefreshStatus {
    if (!isCurrent()) return CountRefreshStatus.SUPERSEDED
    return try {
        val inventoryOk = readInventory()
        if (!isCurrent()) return CountRefreshStatus.SUPERSEDED
        val statsResult = readStats()
        if (!isCurrent()) return CountRefreshStatus.SUPERSEDED
        if (!inventoryOk) onCurrentFailure()
        publishStats(statsResult)
        if (inventoryOk) CountRefreshStatus.DONE else CountRefreshStatus.FAILED
    } catch (e: CancellationException) {
        if (isCurrent()) onCurrentFailure()
        throw e
    } catch (_: Exception) {
        if (isCurrent()) {
            onCurrentFailure()
            CountRefreshStatus.FAILED
        } else CountRefreshStatus.SUPERSEDED
    }
}
