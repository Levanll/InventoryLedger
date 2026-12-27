package cn.levanll.inventory.domain

import android.content.Context
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Process
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Inactive native pre-commit staging only. No commit, PendingIntent,
 * installer launch, permission request, arbitrary path or synthetic signer.
 * The same owning worker serializes operations; owner cancellation changes
 * current() rather than calling session methods concurrently.
 */
internal class AndroidOriginalSessionStager(
    context: Context,
    private val inspector: AndroidOriginalArchiveInspector,
    private val source: OriginalPrivateFileStage.Receipt,
    private val checked: OriginalInstallTrust.Checked,
    private val current: () -> Boolean
) {
    private val app = context.applicationContext
    private val gate = AtomicBoolean()
    private val uncertain = AtomicBoolean()
    val cleanupUnconfirmed: Boolean get() = uncertain.get() || inspector.cleanupUnconfirmed
    private val installer: PackageInstaller = app.packageManager.packageInstaller
    private var attempted = false
    private var creationAttempted = false
    private var openSessionAttempted = false
    private var ownedId: Int? = null
    private var ownedCreatedMillis: Long? = null
    private var ownedSession: PackageInstaller.Session? = null
    private var ready: StagedReceipt? = null

    // A staged receipt is not install authority, and no session ID/handle
    // escapes to the caller. The exact object is the only discard capability.
    class StagedReceipt internal constructor(internal val source: OriginalPrivateFileStage.Receipt,
                                             internal val checked: OriginalInstallTrust.Checked)
    sealed interface Result {
        data class Ready(val receipt: StagedReceipt) : Result
        data class Rejected(val cleanupVerified: Boolean) : Result
        data class Discarded(val cleanupVerified: Boolean) : Result
        data object NotAdmitted : Result
    }

    private fun demand(ok: Boolean) {
        if (!ok) throw IOException("Update staging refused")
    }

    private fun requireCurrent() {
        demand(!cleanupUnconfirmed && current() && !cleanupUnconfirmed)
    }

    private fun exactApp() = app.packageName == OriginalUpdateTrust.PACKAGE &&
        app.applicationInfo.uid == Process.myUid()

    private fun ownInfo(id: Int, first: Boolean = false) {
        try {
            val info = installer.getSessionInfo(id) ?: throw IOException("Update session unavailable")
            demand(exactApp() && info.sessionId == id && info.installerPackageName == app.packageName &&
                info.appPackageName == OriginalUpdateTrust.PACKAGE)
            if (Build.VERSION.SDK_INT >= 26) demand(!info.isSealed)
            if (Build.VERSION.SDK_INT >= 27) demand(info.mode == PackageInstaller.SessionParams.MODE_FULL_INSTALL &&
                info.size == source.bytes)
            if (Build.VERSION.SDK_INT >= 29)
                demand(!info.isCommitted && !info.isMultiPackage && !info.isStaged && info.user == Process.myUserHandle())
            if (Build.VERSION.SDK_INT >= 30) {
                val created = info.createdMillis
                demand(created > 0L)
                if (first) ownedCreatedMillis = created else demand(ownedCreatedMillis == created)
            }
            if (Build.VERSION.SDK_INT >= 31)
                demand(info.requireUserAction == PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            if (Build.VERSION.SDK_INT >= 34) demand(info.installerUid == Process.myUid())
        } catch (failure: Throwable) {
            // No name/ID match guessed after an ambiguous observation.
            uncertain.set(true)
            throw failure
        }
    }

    private fun oneBase(session: PackageInstaller.Session, empty: Boolean = false) {
        try {
            val names = session.names
            if (empty) demand(names.isEmpty())
            else demand(names.size == 1 && names[0] == "base.apk")
        } catch (failure: Throwable) {
            uncertain.set(true)
            throw failure
        }
    }

    fun stage(): Result {
        if (!gate.compareAndSet(false, true)) return Result.NotAdmitted
        try {
            if (attempted) return Result.NotAdmitted
            attempted = true
            try {
                requireCurrent()
                demand(exactApp() && source.bytes in 1L..OriginalUpdateTrust.MAX_APK_BYTES &&
                    source.sha256.matches(Regex("[0-9a-f]{64}")) &&
                    checked.archive.bytes == source.bytes && checked.archive.sha256 == source.sha256 &&
                    inspector.verify(source) == checked)
                requireCurrent()
                // API26+ unknown-app setting is user-controlled. This lane
                // never navigates, requests or changes that setting.
                if (Build.VERSION.SDK_INT >= 26) demand(app.packageManager.canRequestPackageInstalls())
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(OriginalUpdateTrust.PACKAGE)
                params.setSize(source.bytes)
                if (Build.VERSION.SDK_INT >= 31)
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                requireCurrent()
                creationAttempted = true
                val id = try { installer.createSession(params) }
                    catch (failure: Throwable) { uncertain.set(true); throw failure }
                if (id <= 0) { uncertain.set(true); throw IOException("Update session unavailable") }
                ownedId = id
                ownInfo(id, first = true)
                requireCurrent()
                openSessionAttempted = true
                val session = try { installer.openSession(id) }
                    catch (failure: Throwable) { uncertain.set(true); throw failure }
                ownedSession = session
                ownInfo(id)
                requireCurrent()
                oneBase(session, empty = true)
                requireCurrent()
                // Every sink write is freshly owner-bound. D4 rehashes its
                // exact sealed source, and the staged object is separately
                // re-opened after fsync and writer close below.
                withOwnedResource({ session.openWrite("base.apk", 0, source.bytes) }) { output ->
                    requireCurrent()
                    var written = 0L
                    val sink = object : OutputStream() {
                        override fun write(b: Int) = throw IOException("Update staging write refused")
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            requireCurrent()
                            demand(off >= 0 && len > 0 && off <= b.size && len <= b.size-off &&
                                len.toLong() <= source.bytes-written)
                            output.write(b, off, len)
                            written += len
                            requireCurrent()
                        }
                    }
                    demand(inspector.copyVerifiedBytes(source, checked, sink) && written == source.bytes)
                    requireCurrent()
                    session.fsync(output)
                    requireCurrent()
                }
                ownInfo(id)
                requireCurrent()
                oneBase(session)
                withOwnedResource({ session.openRead("base.apk") }) { input ->
                    demand(SessionBytes.matches(input, source.bytes, source.sha256) { requireCurrent() })
                }
                ownInfo(id)
                requireCurrent()
                oneBase(session)
                demand(inspector.verify(source) == checked)
                requireCurrent()
                ownInfo(id)
                oneBase(session)
                requireCurrent()
                val result = StagedReceipt(source, checked)
                ready = result
                return Result.Ready(result)
            } catch (failure: Throwable) {
                return reject(failure)
            }
        } finally { gate.set(false) }
    }

    /** Caller must discard this exact staged receipt if not continued by a separately reviewed future adapter. */
    fun discard(expected: StagedReceipt): Result {
        if (!gate.compareAndSet(false, true)) return Result.NotAdmitted
        try {
            if (ready !== expected) return Result.NotAdmitted
            return Result.Discarded(reject(IOException("Update staging cancelled")).cleanupVerified)
        } finally { gate.set(false) }
    }

    private inline fun <C : Closeable, T> withOwnedResource(open: () -> C, block: (C) -> T): T {
        requireCurrent()
        // Failed open can hide physical allocation; never guess it is absent.
        val resource = try { open() } catch (failure: Throwable) {
            uncertain.set(true); throw failure
        }
        var primary: Throwable? = null
        try { return block(resource) } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            try { resource.close() } catch (failure: Throwable) {
                uncertain.set(true)
                throw primary?.let { merge(it, failure) } ?: failure
            }
        }
    }

    private fun reject(failure: Throwable): Result.Rejected {
        ready = null
        val id = ownedId
        val session = ownedSession
        ownedId = null
        ownedSession = null // detach before any sole close/abandon
        var terminal = failure
        var cleaned = !creationAttempted
        var abandoned = false
        // Known ID with no open attempt may be abandoned by exact ID
        // after fresh owner observation. Unknown open/allocation or identity
        // never authorizes a guessed path/ID or cleanup retry.
        if (id != null && (session != null || !openSessionAttempted) && !uncertain.get()) {
            try {
                ownInfo(id)
                if (session != null) session.abandon() else installer.abandonSession(id)
                abandoned = true
            } catch (cleanup: Throwable) {
                uncertain.set(true)
                terminal = merge(terminal, cleanup)
            }
        }
        if (session != null) {
            try { session.close() } catch (cleanup: Throwable) {
                uncertain.set(true)
                terminal = merge(terminal, cleanup)
            }
        }
        if (abandoned && id != null && !uncertain.get()) {
            try {
                cleaned = installer.getSessionInfo(id) == null
            } catch (cleanup: Throwable) {
                terminal = merge(terminal, cleanup)
            }
        }
        if (!cleaned) uncertain.set(true)
        if (terminal is CancellationException || terminal is Error || terminal !is Exception) throw terminal
        return Result.Rejected(cleaned)
    }

    private fun rank(t: Throwable) = when (t) {
        is Error -> 3
        is CancellationException -> 2
        else -> 1
    }
    private fun merge(a: Throwable, b: Throwable): Throwable {
        if (a === b) return a
        return if (rank(b) > rank(a)) { b.addSuppressed(a); b }
        else { a.addSuppressed(b); a }
    }

    /** Same actual capped stream hash used by native session readback. */
    internal object SessionBytes {
        fun matches(input: InputStream, expected: Long, sha: String, gate: () -> Unit): Boolean {
            if (expected !in 1L..OriginalUpdateTrust.MAX_APK_BYTES || !sha.matches(Regex("[0-9a-f]{64}"))) return false
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(8192)
            var count = 0L
            while (true) {
                gate()
                val limit = minOf(buffer.size.toLong(), expected-count+1).toInt()
                val n = input.read(buffer,0,limit)
                gate()
                if (n == -1) break
                if (n !in 1..limit || n.toLong() > expected-count) return false
                digest.update(buffer,0,n)
                count += n.toLong()
            }
            gate()
            return count == expected && digest.digest().joinToString("") {
                "%02x".format(it.toInt() and 255)
            } == sha
        }
    }
}
