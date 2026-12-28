package cn.levanll.inventory.domain

import android.content.Context
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dormant native exact staging and sole guarded commit. No production UI
 * caller, installer launch, permission request, arbitrary path or synthetic signer.
 * The same owning worker serializes operations; owner cancellation changes
 * current() rather than calling session methods concurrently.
 */
internal class AndroidOriginalSessionStager(
    context: Context,
    private val inspector: AndroidOriginalArchiveInspector,
    private val source: OriginalPrivateFileStage.Receipt,
    private val checked: OriginalInstallTrust.Checked,
    private val marker:AndroidOriginalInstallFence.Lease,
    private val worker:OriginalInstallFence.WorkerAuthority,
    private val initialMarker:OriginalInstallFence.Record,
    private val current: () -> Boolean
) {
    private val app = context.applicationContext
    private val gate = AtomicBoolean()
    private val uncertain = AtomicBoolean()
    val cleanupUnconfirmed: Boolean get() = uncertain.get() || inspector.cleanupUnconfirmed || marker.cleanupUnconfirmed(worker)
    private val installer: PackageInstaller = app.packageManager.packageInstaller
    private var attempted = false
    private val commitAttempted=AtomicBoolean()
    val commitWasAttempted:Boolean get()=commitAttempted.get()
    private val markerCloseAttempted=AtomicBoolean()
    val markerCloseWasAttempted:Boolean get()=markerCloseAttempted.get()
    private var creationAttempted = false
    private var openSessionAttempted = false
    private var ownedId: Int? = null
    private var ownedWitness: SessionWitness? = null
    private var ownedSession: PackageInstaller.Session? = null
    private var ready: StagedReceipt? = null
    private var createdMarker:OriginalInstallFence.Created?=null
    private var terminalCleanup:CleanupWitness?=null
    private var issuedCleanup:CleanupWitness?=null
    private var commitDrain:NativeCommitDrain?=null
    internal class NativeCommitDrain internal constructor(internal val registration:AndroidOriginalInstallerCallback.Registration,
        internal val accepted:Boolean,internal val drained:Boolean)

    // A staged receipt is not install authority, and no session ID/handle
    // escapes to the caller. The exact object is the only discard capability.
    class StagedReceipt internal constructor(internal val source: OriginalPrivateFileStage.Receipt,
        internal val checked: OriginalInstallTrust.Checked,internal val created:OriginalInstallFence.Created)
    /** Exact native known no-call Session cleanup; no generic boolean permit. */
    class CleanupWitness internal constructor(internal val marker:AndroidOriginalInstallFence.Lease,
        internal val initial:OriginalInstallFence.Record,internal val source:OriginalPrivateFileStage.Receipt,
        internal val created:OriginalInstallFence.Created?,internal val session:OriginalInstallFence.Session?,
        internal val noAllocation:Boolean)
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

    // Capture immutable identity at initial exact admission. Optional fields
    // correspond only to public API levels available on that device.
    private data class SessionWitness(val id:Int,val installer:String,val target:String,
        val mode:Int?,val size:Long?,val user:UserHandle?,val multi:Boolean?,
        val staged:Boolean?,val created:Long?,val userAction:Int?,val installerUid:Int?)

    private fun witness(id:Int, info:PackageInstaller.SessionInfo):SessionWitness {
        demand(exactApp() && info.sessionId==id && info.installerPackageName==app.packageName &&
            info.appPackageName==OriginalUpdateTrust.PACKAGE)
        val mode=if(Build.VERSION.SDK_INT>=27)info.mode else null
        val size=if(Build.VERSION.SDK_INT>=27)info.size else null
        if(Build.VERSION.SDK_INT>=27)
            demand(mode==PackageInstaller.SessionParams.MODE_FULL_INSTALL&&size==source.bytes)
        val user=if(Build.VERSION.SDK_INT>=29)info.user else null
        val multi=if(Build.VERSION.SDK_INT>=29)info.isMultiPackage else null
        val staged=if(Build.VERSION.SDK_INT>=29)info.isStaged else null
        if(Build.VERSION.SDK_INT>=29)
            demand(!info.isCommitted&&multi==false&&staged==false&&user==Process.myUserHandle())
        val created=if(Build.VERSION.SDK_INT>=30)info.createdMillis else null
        if(Build.VERSION.SDK_INT>=30)demand(created!=null&&created>0L)
        val action=if(Build.VERSION.SDK_INT>=31)info.requireUserAction else null
        if(Build.VERSION.SDK_INT>=31)demand(action==PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        val installerUid=if(Build.VERSION.SDK_INT>=34)info.installerUid else null
        if(Build.VERSION.SDK_INT>=34)demand(installerUid==Process.myUid())
        return SessionWitness(id,app.packageName,OriginalUpdateTrust.PACKAGE,mode,size,user,multi,staged,
            created,action,installerUid)
    }

    private fun ownInfo(id: Int, first: Boolean = false) {
        try {
            val info = installer.getSessionInfo(id) ?: throw IOException("Update session unavailable")
            if (Build.VERSION.SDK_INT >= 26) demand(!info.isSealed)
            val observed=witness(id,info)
            if(first){demand(ownedWitness==null);ownedWitness=observed}
            else demand(ownedWitness==observed)
        } catch (failure: Throwable) {
            // No name/ID match guessed after an ambiguous observation.
            uncertain.set(true)
            throw failure
        }
    }

    private fun settleAbandoned(id:Int):Boolean {
        val expected=ownedWitness?:return false
        if(expected.id!=id)return false
        return SessionAbsence.settle(observe={
            demand(exactApp())
            val info=installer.getSessionInfo(id)
            if(info==null)SessionAbsence.Observation.ABSENT
            else SessionAbsence.present(expected.created!=null){witness(id,info)==expected}
        },now=SystemClock::elapsedRealtime,pause=SystemClock::sleep)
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

    internal fun belongsTo(lease:AndroidOriginalInstallFence.Lease,authority:OriginalInstallFence.WorkerAuthority,
        initial:OriginalInstallFence.Record):Boolean=marker===lease&&worker===authority&&initialMarker===initial

    fun stage(): Result {
        if (!gate.compareAndSet(false, true)) return Result.NotAdmitted
        try {
            if (attempted||!marker.isBoundStager(worker,this)) return Result.NotAdmitted
            attempted = true
            try {
                requireCurrent()
                demand(exactApp() && source.bytes in 1L..OriginalUpdateTrust.MAX_APK_BYTES &&
                    source.sha256.matches(Regex("[0-9a-f]{64}")) &&
                    checked.archive.bytes == source.bytes && checked.archive.sha256 == source.sha256 &&
                    inspector.verify(source) == checked)
                requireCurrent()
                demand(marker.currentRecord(worker)===initialMarker&&
                    initialMarker.phase==OriginalInstallFence.Phase.CREATING&&
                    initialMarker.target==OriginalInstallFence.from(checked))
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
                val witness=ownedWitness?:throw IOException("Update session unavailable")
                val sessionIdentity=OriginalInstallFence.Session(id,witness.created?:0L)
                // A marker failure is distinct from native Session identity:
                // a known exact uncommitted Session can still be abandoned,
                // but the uncertain durable marker remains held.
                val recorded=marker.markCreated(worker,initialMarker.copy(
                    phase=OriginalInstallFence.Phase.CREATED,session=sessionIdentity))
                    ?:throw IOException("Update session marker unavailable")
                createdMarker=recorded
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
                val result = StagedReceipt(source,checked,createdMarker?:throw IOException("Update session marker unavailable"))
                ready = result
                return Result.Ready(result)
            } catch (failure: Throwable) {
                return reject(failure)
            }
        } finally { gate.set(false) }
    }

    /** Fresh same source signature and independently read exact Session before retirement. */
    fun verifyBeforeRetirement(expected:StagedReceipt):OriginalInstallTrust.Checked? =
        verifyStaged(expected,null)

    /**
     * Source already retired with exact verified witness. Re-observe actual
     * installed identity and independently hash same exact staged bytes against
     * the previously verified archive. No claim source still readable.
     */
    fun verifyAfterRetirement(expected:StagedReceipt,retired:OriginalInstallFence.SourceRetired):
        OriginalInstallTrust.Checked?=verifyStaged(expected,retired)

    private fun verifyStaged(expected:StagedReceipt,retired:OriginalInstallFence.SourceRetired?):
        OriginalInstallTrust.Checked? {
        if(!gate.compareAndSet(false,true))return null
        try{return verifyStagedOwned(expected,retired)}
        finally{gate.set(false)}
    }

    private fun verifyStagedOwned(expected:StagedReceipt,retired:OriginalInstallFence.SourceRetired?):
        OriginalInstallTrust.Checked? {
        try {
            if(commitAttempted.get()||ready!==expected||expected.created!==createdMarker)return null
            requireCurrent()
            val id=ownedId?:return null
            val session=ownedSession?:return null
            val record=marker.currentRecord(worker)?:return null
            if(retired==null){
                demand(record===expected.created.record)
            }else{
                demand(retired.created===expected.created&&retired.source===source&&
                    inspector.exactRetirement(retired.retirement)&&
                    record.target==retired.record.target&&record.session==retired.record.session&&
                    (record.phase==OriginalInstallFence.Phase.SOURCE_RETIRED||
                        record.phase==OriginalInstallFence.Phase.COMMIT_RESERVED))
            }
            if(Build.VERSION.SDK_INT>=26)demand(app.packageManager.canRequestPackageInstalls())
            requireCurrent()
            ownInfo(id);oneBase(session)
            withOwnedResource({session.openRead("base.apk")}){input->
                demand(SessionBytes.matches(input,source.bytes,source.sha256){requireCurrent()})
            }
            requireCurrent()
            ownInfo(id);oneBase(session)
            val fresh=if(retired==null)inspector.verify(source)
                else inspector.installedObservation()?.takeIf{it==checked.installed}?.let{checked.copy(installed=it)}
            demand(fresh==checked)
            requireCurrent()
            ownInfo(id);oneBase(session)
            if(Build.VERSION.SDK_INT>=26)demand(app.packageManager.canRequestPackageInstalls())
            requireCurrent()
            if(retired!=null)demand(inspector.exactRetirement(retired.retirement))
            return fresh
        }catch(t:CancellationException){throw t}
        catch(_:Exception){return null}
    }

    private fun exactPermit(expected:OriginalUpdateOwner.InstallPermit):Boolean {
        val staged=ready?:return false
        val reservation=expected.reservation
        val receipt=expected.permit.receipt
        return !commitAttempted.get()&&expected.prepared.staged===staged&&
            expected.prepared.marker===createdMarker&&staged.created===createdMarker&&
            reservation.retired.created===createdMarker&&reservation.retired.source===source&&
            receipt.selection===source.selection&&receipt.fileToken===source.fileToken&&receipt.checked==checked&&
            marker.isBoundStager(worker,this)&&marker.ownsReservation(worker,reservation)&&
            marker.currentRecord(worker)===reservation.record&&
            inspector.exactRetirement(reservation.retired.retirement)
    }
    /** Exact native issuer registration admission, before any PendingIntent. */
    internal fun canRegisterCommit(expected:OriginalUpdateOwner.InstallPermit):Boolean {
        if(!gate.compareAndSet(false,true))return false
        try{requireCurrent();return exactPermit(expected)}
        catch(t:CancellationException){throw t}
        catch(_:Exception){return false}
        finally{gate.set(false)}
    }

    enum class CommitResult { NOT_ADMITTED, ATTEMPTED_WAIT, ATTEMPTED_HELD }

    /**
     * Dormant sole actual call. No caller-supplied IntentSender. Fresh exact
     * native Session/installed identity/permission/readback after durable
     * reservation and C1 permit, then owner current immediately before the
     * exact registry's one sender claim. After claim the race may win; no
     * cancellation promise. Once attempted, never abandon or clear marker.
     */
    internal fun commit(expected:OriginalUpdateOwner.InstallPermit,
        registration:AndroidOriginalInstallerCallback.Registration,
        grant:OriginalUpdateOwner.DownloadGrant):CommitResult {
        if(!gate.compareAndSet(false,true))return CommitResult.NOT_ADMITTED
        try{
            if(registration.permit!==expected||registration.issuer!==this||registration.grant!==grant||!exactPermit(expected))
                return CommitResult.NOT_ADMITTED
            val staged=ready?:return CommitResult.NOT_ADMITTED
            val session=ownedSession?:return CommitResult.NOT_ADMITTED
            if(verifyStagedOwned(staged,expected.reservation.retired)!=checked||!exactPermit(expected))
                return CommitResult.NOT_ADMITTED
            requireCurrent()
            val prepared=AndroidOriginalInstallerCallback.prepareNativeSender(registration,expected,this)
                ?:return CommitResult.NOT_ADMITTED
            // Actual sender retrieval is complete. The same original owner
            // rechecks current persisted consent and actual physical Job,
            // then the exact registry begins the gate under that owner lock.
            val claim=OriginalUpdateOwner.claimNativeCommit(grant,expected,registration,prepared)
                ?:return CommitResult.NOT_ADMITTED
            // The arbitrary grant callback never supplies the sender. Only
            // the independently bound registry's exact issued token can
            // release its private actual PI sender once.
            val sender=AndroidOriginalInstallerCallback.consumeClaimedForNative(registration,expected,this,grant,claim)
                ?:return CommitResult.NOT_ADMITTED
            // Only local assignments between exact claim and attempted call;
            // the already-admitted owner may race later revoke. Never retry.
            commitAttempted.set(true)
            ready=null
            ownedSession=null
            var accepted=false
            var drained=false
            var terminal:Throwable?=null
            try{session.commit(sender);accepted=true}
            catch(t:Throwable){terminal=t;uncertain.set(true)}
            finally{
                // Exact known handle detached and closed once even on throw.
                // No abandon, deletion or replacement Session.
                try{session.close();drained=true}catch(t:Throwable){
                    terminal=terminal?.let{merge(it,t)}?:t;uncertain.set(true)
                }
            }
            // Retain durable COMMIT_RESERVED bytes, close only known marker
            // descriptors. A failed close must not publish pending authority.
            var markerClosed=false
            markerCloseAttempted.set(true)
            try{markerClosed=marker.close(worker);if(!markerClosed)uncertain.set(true)}
            catch(t:Throwable){terminal=terminal?.let{merge(it,t)}?:t;uncertain.set(true)}
            // Store actual completion on the concrete issuer. The registry
            // consumes it only after this function's gate finally released.
            val clean=drained&&markerClosed&&!uncertain.get()
            commitDrain=NativeCommitDrain(registration,accepted,clean)
            terminal?.let{if(it is Error||it is CancellationException||it !is Exception)throw it}
            return if(accepted&&clean)CommitResult.ATTEMPTED_WAIT else CommitResult.ATTEMPTED_HELD
        }catch(t:CancellationException){throw t}
        catch(e:Exception){if(commitAttempted.get()){uncertain.set(true);return CommitResult.ATTEMPTED_HELD};return CommitResult.NOT_ADMITTED}
        finally{gate.set(false)}
    }

    /** Exact actual completion, not caller-supplied booleans; no claim while commit gate busy. */
    internal fun takeCommitDrain(expected:AndroidOriginalInstallerCallback.Registration):NativeCommitDrain? {
        if(!gate.compareAndSet(false,true))return null
        try{
            val proof=commitDrain?:return null
            if(proof.registration!==expected||expected.issuer!==this||!commitAttempted.get()||
                !markerCloseAttempted.get()||ownedSession!=null||ready!=null)return null
            commitDrain=null
            return proof
        }finally{gate.set(false)}
    }

    /** Caller must discard this exact staged receipt if not continued by a separately reviewed future adapter. */
    fun discard(expected: StagedReceipt): Result {
        if (!gate.compareAndSet(false, true)) return Result.NotAdmitted
        try {
            if (commitAttempted.get()||ready !== expected) return Result.NotAdmitted
            return Result.Discarded(reject(IOException("Update staging cancelled")).cleanupVerified)
        } finally { gate.set(false) }
    }

    /** One observation of exact native terminal cleanup, including fatal/cancel cleanup. */
    fun takeCleanupWitness():CleanupWitness? {
        if(!gate.compareAndSet(false,true))return null
        try {
            val proof=terminalCleanup
            terminalCleanup=null
            return if(commitAttempted.get()||uncertain.get())null else proof?.also{issuedCleanup=it}
        }finally{gate.set(false)}
    }

    internal fun consumeCleanup(expected:CleanupWitness,retirement:OriginalPrivateFileStage.RetirementWitness):Boolean {
        if(!gate.compareAndSet(false,true))return false
        try {
            if(commitAttempted.get()||issuedCleanup!==expected||uncertain.get()||expected.source!==retirement.source||
                !inspector.exactRetirement(retirement))return false
            issuedCleanup=null
            return true
        }finally{gate.set(false)}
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
        if(commitAttempted.get()){uncertain.set(true);throw IllegalStateException("Attempted update cannot be abandoned")}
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
                // AOSP can remove the active session asynchronously after the
                // sole abandon/close. Read-only bounded settle; never retry a setter.
                cleaned = settleAbandoned(id)
            } catch (cleanup: Throwable) {
                terminal = merge(terminal, cleanup)
            }
        }
        if (!cleaned) uncertain.set(true)
        if(cleaned&&!uncertain.get()){
            // Exact known no-call cleanup only. Attempted call paths never enter
            // reject. Unknown durable marker/retirement still prevents clear.
            val native=ownedWitness
            val created=createdMarker
            if(!creationAttempted&&id==null&&native==null&&created==null)
                terminalCleanup=CleanupWitness(marker,initialMarker,source,null,null,true)
            else if(abandoned&&id!=null&&native!=null&&native.id==id&&created!=null)
                terminalCleanup=CleanupWitness(marker,initialMarker,source,created,
                    OriginalInstallFence.Session(id,native.created?:0L),false)
        }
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

    /**
     * Read-only post-abandon observations. Two consecutive exact nulls;
     * reappearance, foreign identity, unknown/exception or cap fails closed.
     * Elapsed cap bounds the caller's polling policy, not a Binder deadline.
     */
    internal object SessionAbsence {
        enum class Observation { ABSENT, SAME, MISMATCH }
        // API24–29 cannot observe creation time; a still-present ID is not
        // enough to claim the same post-abandon session. No weaker polling.
        fun present(hasCreationWitness:Boolean,exact:()->Boolean):Observation =
            if(hasCreationWitness&&exact())Observation.SAME else Observation.MISMATCH
        fun settle(observe:()->Observation,now:()->Long,pause:(Long)->Unit):Boolean {
            val start=now()
            if(start<0L)return false
            fun inBudget():Boolean {
                val current=now()
                return current>=start && current-start<5000L
            }
            var sawAbsent=false
            repeat(101){index ->
                if(!inBudget())return false
                val current=observe()
                if(!inBudget())return false
                when(current){
                    Observation.ABSENT -> {
                        if(sawAbsent)return true
                        sawAbsent=true
                    }
                    Observation.SAME -> {
                        if(sawAbsent)return false
                        if(index<100)pause(50L)
                    }
                    Observation.MISMATCH -> return false
                }
            }
            return false
        }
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
