package cn.levanll.inventory.domain

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import java.security.MessageDigest
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.CancellationException

/**
 * Inactive public Android signing-flag adapter. AOSP API24/34 implementations
 * verify archive contents with these flags; hosted positive/tampered cases
 * remain required. No installer, network, generic path or debug pin override.
 */
internal class AndroidOriginalArchiveInspector(
    context: Context,
    selection: OriginalInstallSession.Selection,
    owner: OriginalBoundedTransport.DownloadOwner,
    transport: OriginalBoundedTransport
) {
    private val app = context.applicationContext
    private val store = AndroidPrivateUpdateStore(app)
    private val stage = OriginalPrivateFileStage(selection, owner, transport, store)
    private var verifiedRetirement:OriginalPrivateFileStage.RetirementWitness?=null

    internal val cleanupUnconfirmed: Boolean get() = stage.cleanupUnconfirmed || store.cleanupUnconfirmed

    internal fun download(): OriginalPrivateFileStage.Result = stage.stage()
    internal fun discard(receipt: OriginalPrivateFileStage.Receipt): OriginalPrivateFileStage.Result = stage.discard(receipt)

    /** Exact terminal witness from this composite; native uncertainty always wins. */
    internal fun finishRetirement(receipt: OriginalPrivateFileStage.Receipt): Boolean =
        retireVerified(receipt)!=null

    /** Same composite, one exact terminal native ownership witness. */
    internal fun retireVerified(receipt:OriginalPrivateFileStage.Receipt):OriginalPrivateFileStage.RetirementWitness? {
        val witness=stage.finishRetirementWitness(receipt)?:return null
        return witness.takeIf{!cleanupUnconfirmed&&it.source===receipt}?.also{verifiedRetirement=it}
    }
    /** This same composite's exact successful retirement, no matching-fields waiver. */
    internal fun exactRetirement(expected:OriginalPrivateFileStage.RetirementWitness):Boolean=
        verifiedRetirement===expected&&!cleanupUnconfirmed
    internal data class MetadataOnly(val packageName: String, val versionName: String, val versionCode: Long)

    companion object {
        @Suppress("DEPRECATION")
        internal fun signingFlags(): Int =
            if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        private val version = Regex("""(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})""")

        /** Actual current original identity only; no network or archive. */
        internal fun observeInstalled(context:Context):OriginalInstallTrust.Identity? = safe {
            val app=context.applicationContext
            if(app.packageName!=OriginalUpdateTrust.PACKAGE||app.applicationInfo.uid!=Process.myUid())
                return@safe null
            @Suppress("DEPRECATION")
            val info=app.packageManager.getPackageInfo(app.packageName,signingFlags())
            if(info.applicationInfo?.uid!=Process.myUid())return@safe null
            identity(info)
        }

        @Suppress("DEPRECATION")
        private fun identity(info: PackageInfo): OriginalInstallTrust.Identity? {
            if (info.packageName != OriginalUpdateTrust.PACKAGE || info.applicationInfo == null ||
                !info.splitNames.isNullOrEmpty() || !info.applicationInfo?.splitSourceDirs.isNullOrEmpty()) return null
            val name = info.versionName ?: return null
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            if (!name.matches(version) || code !in 1L..2_100_000_000L) return null
            val signers = if (Build.VERSION.SDK_INT >= 28) {
                val signing = info.signingInfo ?: return null
                if (signing.hasMultipleSigners()) return null
                signing.apkContentsSigners
            } else info.signatures
            if (signers == null || signers.size != 1) return null
            val signer = signers[0] ?: return null
            val certificate = signer.toByteArray()
            if (certificate.size !in 1..32768) return null
            val digest = MessageDigest.getInstance("SHA-256").digest(certificate)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val actualFlags = info.applicationInfo?.flags ?: return null
            return OriginalInstallTrust.Identity(info.packageName, name, code,
                Collections.singletonList(digest), debuggable = actualFlags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        }
    
        private inline fun <T> safe(block: () -> T?): T? = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Do not log raw platform errors/paths. Android itself may log parse errors.
            null
        }
    }

    /** Typed observation only, not C1 eligibility or an installer permit. */
    internal fun installedObservation(): OriginalInstallTrust.Identity? = observeInstalled(app)

    /**
     * Exact current reference D3 receipt and same owned object, hash checked
     * before and after public platform archive signing verification. This
     * observation alone is not trusted signer admission; no test pin override.
     */
    internal fun archiveObservation(
        receipt: OriginalPrivateFileStage.Receipt
    ): OriginalInstallTrust.Identity? = safe {
        if (!currentReceipt(receipt)) return@safe null
        val info = store.archiveInfo(receipt.fileToken, signingFlags())
        val observed = info?.let { identity(it) }
        if (!currentReceipt(receipt)) return@safe null
        observed
    }

    /** Diagnostic only: no signing flag, no authority; used to distinguish tamper from parse failure. */
    internal fun unsignedMetadataOnly(receipt: OriginalPrivateFileStage.Receipt): MetadataOnly? = safe {
        if (!currentReceipt(receipt)) return@safe null
        val info = store.archiveInfo(receipt.fileToken, 0) ?: return@safe null
        val name = info.versionName ?: return@safe null
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        if (!currentReceipt(receipt)) return@safe null
        MetadataOnly(info.packageName, name, code)
    }

    /** C1 eligibility inputs only, never an install permit. Caller must discard on rejection. */
    internal fun verify(
        receipt: OriginalPrivateFileStage.Receipt
    ): OriginalInstallTrust.Checked? = safe {
        if (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 ||
            !currentReceipt(receipt)) return@safe null
        val before = installedObservation() ?: return@safe null
        if (before.debuggable || before.signerSha256.singleOrNull() != OriginalUpdateTrust.SIGNER) return@safe null
        val archive = archiveObservation(receipt) ?: return@safe null
        val after = installedObservation() ?: return@safe null
        if (before != after || after.debuggable || archive.debuggable ||
            archive.signerSha256.singleOrNull() != OriginalUpdateTrust.SIGNER ||
            !currentReceipt(receipt)) return@safe null
        val checked = OriginalInstallTrust.check(receipt.selection.completion.candidate,
            before, OriginalInstallTrust.ArchiveObservation(receipt.bytes, receipt.sha256,
                archive, signatureVerified = true))
        checked
    }

    /**
     * Exact D4 composite and exact approved C1 observation, not an arbitrary
     * path or token-equivalent store. Independent installer readback is still
     * mandatory; no commit/eligibility comes from this copy.
     */
    internal fun copyVerifiedBytes(
        receipt: OriginalPrivateFileStage.Receipt,
        checked: OriginalInstallTrust.Checked,
        sink: OutputStream
    ): Boolean = safe {
        if (cleanupUnconfirmed || verify(receipt) != checked) return@safe false
        if ((stage.copyVerifiedBytes(receipt, sink) as? OriginalPrivateFileStage.Result.Ready)?.receipt !== receipt)
            return@safe false
        !cleanupUnconfirmed && verify(receipt) == checked
    } ?: false

    private fun currentReceipt(receipt: OriginalPrivateFileStage.Receipt): Boolean =
        (stage.recheck(receipt) as? OriginalPrivateFileStage.Result.Ready)?.receipt === receipt


}
