package cn.levanll.inventory.domain

/**
 * Pure inactive archive/installer eligibility. All observations are typed
 * inputs, not proof that actual bytes/PackageManager/signer verification ran.
 * The future serialized owner must use exact admitted Stage A completion,
 * current consent and bounded private-file receipt provenance, and must
 * independently verify actual archive signatures and installer-bound bytes.
 */
internal object OriginalInstallTrust {
    private val version = Regex("""(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})""")
    private val sha = Regex("[0-9a-f]{64}")
    private val commit = Regex("[0-9a-f]{40}")
    private const val MAX_CODE = 2_100_000_000L
    private const val BASE = "https://github.com/Levanll/InventoryLedger/releases/download/"

    /** Current complete signer set only, never a signing-history substitute. */
    data class Identity(
        val packageName: String,
        val versionName: String,
        val versionCode: Long,
        val signerSha256: List<String>,
        /** Actual PackageManager applicationInfo.flags FLAG_DEBUGGABLE observation. */
        val debuggable: Boolean
    )

    data class ArchiveObservation(
        val bytes: Long,
        val sha256: String,
        val identity: Identity,
        /** Actual full archive signature validation required of the later adapter. */
        val signatureVerified: Boolean
    )

    internal data class Checked(val installed: Identity, val archive: ArchiveObservation)

    private fun parts(value: String): List<Int>? =
        version.matchEntire(value)?.groupValues?.drop(1)?.map { it.toInt() }

    private fun newer(remote: String, installed: String): Boolean {
        val a = parts(remote) ?: return false
        val b = parts(installed) ?: return false
        for (i in 0..2) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    private fun exactlyTrustedSigner(signers: List<String>): Boolean {
        // Never use Collection.toList(): its singleton optimization can
        // read size==1, then select only the first element of a changed list.
        // Read at most one element and reject evidence of a second; the real
        // adapter must supply an already owned immutable complete signer set.
        return try {
            if (signers.size != 1) return false
            val iterator = signers.iterator()
            if (!iterator.hasNext()) return false
            val only = iterator.next()
            if (only != OriginalUpdateTrust.SIGNER || iterator.hasNext()) return false
            signers.size == 1 && !iterator.hasNext() && signers.size == 1
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun trusted(raw: Identity): Identity? {
        if (raw.packageName != OriginalUpdateTrust.PACKAGE || raw.debuggable ||
            raw.versionCode !in 1L..MAX_CODE || parts(raw.versionName) == null ||
            !exactlyTrustedSigner(raw.signerSha256)) return null
        // Keep an owned non-mutable singleton, not a caller's mutable signer list.
        return raw.copy(signerSha256 = java.util.Collections.singletonList(OriginalUpdateTrust.SIGNER))
    }

    /** Revalidate the typed candidate, actual identity, exact bytes/digest and current signer set. */
    internal fun check(
        candidate: OriginalUpdateTrust.Candidate,
        installedRaw: Identity,
        archiveRaw: ArchiveObservation
    ): Checked? {
        val installed = trusted(installedRaw) ?: return null
        val archiveIdentity = trusted(archiveRaw.identity) ?: return null
        val d = candidate.descriptor
        if (!newer(d.version, installed.versionName) ||
            d.code.toLong() !in 1L..MAX_CODE || d.code.toLong() <= installed.versionCode ||
            !commit.matches(d.sourceCommit) || d.sourceCommit == "0".repeat(40) ||
            d.apkName != "InventoryLedger-${d.version}.apk" ||
            candidate.apkUrl != "$BASE" + "v${d.version}/${d.apkName}" ||
            d.bytes !in 1L..OriginalUpdateTrust.MAX_APK_BYTES || !sha.matches(d.sha256)) return null
        if (!archiveRaw.signatureVerified ||
            archiveIdentity.versionName != d.version || archiveIdentity.versionCode != d.code.toLong() ||
            archiveRaw.bytes != d.bytes || archiveRaw.sha256 != d.sha256) return null
        return Checked(installed, archiveRaw.copy(identity = archiveIdentity))
    }
}

/**
 * Only the current admitted check completion may own a selection/receipt.
 * No actual file ownership or user consent can be inferred from these types.
 * Future adapter must serialize preference writers/revocation and drain
 * cancellation before reenable, mint fileToken from an actual bounded
 * download receipt, hash/verify the same private bytes, and recheck a final
 * installer handoff with no unowned gap or substituted path/URI.
 */
internal class OriginalInstallSession {
    class Selection internal constructor(
        internal val completion: OriginalUpdateCheckSession.Completion.Verified,
        internal val reservedLast: Long
    )
    class Receipt internal constructor(
        internal val selection: Selection,
        internal val fileToken: Any,
        internal val checked: OriginalInstallTrust.Checked
    )
    class Permit internal constructor(internal val receipt: Receipt)

    private var selection: Selection? = null
    private var receipt: Receipt? = null
    private var disposed = false

    private fun admittedLast(raw: Map<String, Any?>): Long? =
        OriginalUpdateCheckPolicy.observe(raw).let {
            if (it.consent == OriginalUpdateCheckPolicy.Consent.ALLOWED && it.validLast)
                it.last?.takeIf { last -> last > 0L } else null
        }

    private fun allowed(expected: Selection, raw: Map<String, Any?>): Boolean =
        admittedLast(raw) == expected.reservedLast

    /** Caller must pass the exact still-current verified completion, never recreate it. */
    fun select(
        expected: OriginalUpdateCheckSession.Completion.Verified,
        current: OriginalUpdateCheckSession.Completion.Verified?,
        fresh: Map<String, Any?>
    ): Selection? {
        if (disposed || current !== expected) return null
        val last = admittedLast(fresh) ?: return null
        // Explicit new selection invalidates any previous receipt.
        receipt = null
        return Selection(expected, last).also { selection = it }
    }

    fun acceptReceipt(
        expected: Selection,
        current: OriginalUpdateCheckSession.Completion.Verified?,
        fileToken: Any,
        installed: OriginalInstallTrust.Identity,
        archive: OriginalInstallTrust.ArchiveObservation,
        fresh: Map<String, Any?>
    ): Receipt? {
        if (disposed || selection !== expected || receipt != null) return null
        if (current !== expected.completion || !allowed(expected, fresh)) {
            clear()
            return null
        }
        val checked = OriginalInstallTrust.check(expected.completion.candidate, installed, archive)
        if (checked == null) {
            clear()
            return null
        }
        return Receipt(expected, fileToken, checked).also { receipt = it }
    }

    /**
     * Only explicit user's current install action. Fresh actual archive and
     * installed identity must still equal the receipt, including bytes/hash
     * and current full signer set. Consume once; no automatic installation.
     */
    fun confirm(
        expected: Receipt,
        current: OriginalUpdateCheckSession.Completion.Verified?,
        actualFileToken: Any,
        installed: OriginalInstallTrust.Identity,
        archive: OriginalInstallTrust.ArchiveObservation,
        fresh: Map<String, Any?>,
        explicitUserAction: Boolean
    ): Permit? {
        if (disposed || receipt !== expected || selection !== expected.selection) return null
        if (!explicitUserAction) return null
        val stillCurrent = current === expected.selection.completion && allowed(expected.selection, fresh) &&
            actualFileToken === expected.fileToken
        val checked = if (stillCurrent) OriginalInstallTrust.check(expected.selection.completion.candidate, installed, archive) else null
        // Consume/clear this receipt before returning a one-shot eligibility.
        // Failure requires deliberate new selection, not a hidden retry.
        clear()
        return if (checked != null && checked == expected.checked) Permit(expected) else null
    }

    fun cancel(expected: Selection): Boolean {
        if (selection !== expected) return false
        clear()
        return true
    }

    /** Future serialized owner must call on every consent/current-check invalidation, even if later reenabled. */
    fun invalidateIfChanged(
        current: OriginalUpdateCheckSession.Completion.Verified?,
        fresh: Map<String, Any?>
    ): Selection? {
        val old = selection ?: return null
        if (current === old.completion && allowed(old, fresh)) return null
        clear()
        return old
    }

    fun dispose(): Selection? {
        disposed = true
        val old = selection
        clear()
        return old
    }

    private fun clear() {
        selection = null
        receipt = null
    }
}
