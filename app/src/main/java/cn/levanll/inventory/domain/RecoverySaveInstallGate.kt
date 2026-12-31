package cn.levanll.inventory.domain

import java.util.concurrent.atomic.AtomicReference

/**
 * Narrow process arbitration: selected-document physical save versus actual
 * original installer preparation through terminal/cleanup. Check and Download
 * alone do not claim this gate. Exact tokens are not durable install evidence.
 */
internal class RecoverySaveInstallGate {
    class SaveToken internal constructor()
    class InstallToken internal constructor()
    private val active = AtomicReference<Any?>(null)

    fun trySave(): SaveToken? = SaveToken().takeIf { active.compareAndSet(null, it) }
    fun tryInstall(): InstallToken? = InstallToken().takeIf { active.compareAndSet(null, it) }
    fun ownsInstall(expected: InstallToken?): Boolean = expected != null && active.get() === expected

    /** Caller must possess the exact Job-completion witness, not a UI cancellation. */
    fun releaseSaveAfterDrain(expected: SaveToken): Boolean = active.compareAndSet(expected, null)
    /** Actual installer owner decides whether cleanup is known and no risk remains. */
    fun releaseInstallAfterKnownDrain(expected: InstallToken): Boolean = active.compareAndSet(expected, null)
}

internal val processRecoverySaveInstallGate = RecoverySaveInstallGate()
