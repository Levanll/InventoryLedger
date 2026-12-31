package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.OriginalUpdateOwner
import cn.levanll.inventory.domain.RecoverySaveInstallGate
import cn.levanll.inventory.domain.processRecoverySaveInstallGate

/**
 * Local original-package startup admission, not a network availability test.
 * In particular, OriginalUpdateUiState.state's null-observation Idle fallback
 * must never authorize a save while the native install marker is unconfirmed.
 */
internal fun recoverySaveUpdaterReady(update: OriginalUpdateUiState): Boolean {
    val observed = update.observed ?: return false
    return update.loaded && update.channelReady && !update.busy && observed.trusted &&
        !observed.restartPending && !observed.admission.held && observed.state === OriginalUpdateOwner.State.Idle
}

/** A physical export, not a screen visit, owns this gate until its exact Job completes. */
internal class RecoverySaveDrainGate(private val shared: RecoverySaveInstallGate = RecoverySaveInstallGate()) {
    fun tryClaim(): RecoverySaveInstallGate.SaveToken? = shared.trySave()
    fun release(expected: RecoverySaveInstallGate.SaveToken): Boolean = shared.releaseSaveAfterDrain(expected)
}

internal val processRecoverySaveDrain = RecoverySaveDrainGate(processRecoverySaveInstallGate)

/** Main-confined and one-shot per Settings child. Values are not Parcelable or saved. */
internal class RecoverySaveAdmission<T : Any>(private val drain: RecoverySaveDrainGate) {
    sealed interface Phase<out T> {
        class Consent : Phase<Nothing>
        class Picking : Phase<Nothing>
        class Selected<T : Any> internal constructor(internal val value: T) : Phase<T>
        class Writing : Phase<Nothing>
        class Terminal(val result: Result, val bytes: Int = 0, val hasBlockers: Boolean = false) : Phase<Nothing>
    }
    enum class Result { CANCELLED, UNAVAILABLE, BUSY, UNVERIFIED, VERIFIED }
    class Permit<T : Any> internal constructor(
        internal val value: T, internal val phase: Phase.Writing, internal val drainToken: RecoverySaveInstallGate.SaveToken
    )

    var phase: Phase<T> = Phase.Consent()
        private set
    private var retired = false

    private fun owns(expected: Phase<T>) = !retired && phase === expected
    private fun eligible(expected: Phase<T>, allowed: () -> Boolean) =
        owns(expected) && allowed() && owns(expected)

    fun begin(expected: Phase<T>, allowed: () -> Boolean): Phase.Picking? {
        if (expected !is Phase.Consent || !eligible(expected, allowed)) return null
        val picking = Phase.Picking()
        phase = picking
        return picking
    }

    fun canLaunch(expected: Phase.Picking, allowed: () -> Boolean) = eligible(expected, allowed)

    /** A picker result may arrive before RESUMED, but never starts a write. */
    fun returned(expected: Phase.Picking, selected: T?, allowed: () -> Boolean): Boolean {
        if (!eligible(expected, allowed)) return false
        phase = if (selected == null) Phase.Terminal(Result.CANCELLED) else Phase.Selected(selected)
        return true
    }

    fun pickerUnavailable(expected: Phase.Picking) {
        if (owns(expected)) phase = Phase.Terminal(Result.UNAVAILABLE)
    }

    fun reserve(expected: Phase<T>, allowed: () -> Boolean, currentGrant: (T) -> Boolean): Permit<T>? {
        if (expected !is Phase.Selected || !eligible(expected, allowed)) return null
        val granted = try { currentGrant(expected.value) } catch (_: Exception) { false }
        if (!owns(expected)) return null
        if (!granted) {
            phase = Phase.Terminal(Result.UNAVAILABLE)
            return null
        }
        if (!eligible(expected, allowed)) return null
        val token = drain.tryClaim() ?: run {
            if (owns(expected)) phase = Phase.Terminal(Result.BUSY)
            return null
        }
        if (!owns(expected)) {
            drain.release(token)
            return null
        }
        val writing = Phase.Writing()
        phase = writing
        return Permit(expected.value, writing, token)
    }

    fun canWrite(permit: Permit<T>, allowed: () -> Boolean) = eligible(permit.phase, allowed)

    /** Caller attaches this to the exact Job completion; never release on Cancel alone. */
    fun drained(permit: Permit<T>) { drain.release(permit.drainToken) }

    fun finish(permit: Permit<T>, result: Phase.Terminal, allowed: () -> Boolean) {
        if (canWrite(permit, allowed)) phase = result
    }

    /** Invalidate UI authorization; a physically draining export is still gated. */
    fun preempt() {
        if (retired) return
        if (phase is Phase.Picking || phase is Phase.Selected<*> || phase is Phase.Writing) {
            phase = Phase.Terminal(Result.UNVERIFIED)
        }
    }

    fun retire() {
        preempt()
        retired = true
    }
}
