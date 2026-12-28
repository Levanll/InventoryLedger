package cn.levanll.inventory.domain

import android.content.Context
import cn.levanll.inventory.MainActivity
import cn.levanll.inventory.ui.UpdateSettingsRouteGate
import android.content.SharedPreferences
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Inactive native legacy-setting adapter. This must be the sole process writer
 * of the two update_check keys when activation is reviewed. SharedPreferences
 * is not a cross-process CAS or proof against an uncooperative same-UID writer.
 * No Activity holds the owner; no preference listener is treated as a write
 * detector. Explicit same-value commands go through OriginalUpdateOwner.
 */
internal object AndroidOriginalUpdateRuntime {
    private val lock = Any()
    private var instance: Bound? = null

    /** One owned cancellable Wire per exact check attempt, never reused. */
    internal interface CheckWire : OriginalBoundedTransport.Wire, java.io.Closeable {
        val cleanupUnconfirmed: Boolean
    }
    internal fun interface CheckWireFactory {
        // Construction only, no request; the returned object owns one attempt.
        fun create(current: () -> Boolean): CheckWire
    }
    private val apacheFactory = CheckWireFactory { current -> ApacheOriginalUpdateWire(current) }

    internal class Bound internal constructor(
        private val factory: CheckWireFactory,
        private val store: LegacyStore,
        private val app: Context
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private lateinit var ownerRef: OriginalUpdateOwner
        private val owner: OriginalUpdateOwner get() = ownerRef
        internal fun matchesFactory(expected:CheckWireFactory):Boolean=factory===expected
        internal fun syntheticOwner(expected:CheckWireFactory):OriginalUpdateOwner?=
            if(factory!==apacheFactory&&factory===expected&&
                (app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0)owner else null

        fun state():OriginalUpdateOwner.State=owner.state()
        suspend fun changeConsent(enabled:Boolean):OriginalUpdateOwner.ConsentResult=withContext(Dispatchers.IO){
            if(factory!==apacheFactory||trustedIdentity()==null||enabled&&productionIdentity()==null)
                return@withContext OriginalUpdateOwner.ConsentResult.UNVERIFIED
            owner.changeConsent(enabled)
        }
        suspend fun dismissVerified(expected:OriginalUpdateOwner.CandidateReceipt):Boolean=withContext(Dispatchers.IO){
            factory===apacheFactory&&owner.dismissVerified(expected)
        }
        data class UiObservation(val state:OriginalUpdateOwner.State,val admission:OriginalUpdateOwner.UiAdmission,
            val consent:OriginalUpdateCheckPolicy.Observed?,val trusted:Boolean,val restartPending:Boolean,
            val permissionAllowed:Boolean?,val pending:OriginalUpdateOwner.PendingPresentation?,val proxyDirect:Boolean?=null)
        suspend fun observeUi():UiObservation=withContext(Dispatchers.IO){
            val consent=try{OriginalUpdateCheckPolicy.observe(store.snapshot())}
                catch(e:java.util.concurrent.CancellationException){throw e}catch(_:Exception){null}
            val state=owner.state()
            val pending=if(factory===apacheFactory&&state is OriginalUpdateOwner.State.CommitReserved)
                owner.pendingPresentation() else null
            val permission=if(state is OriginalUpdateOwner.State.Downloaded)try{
                Build.VERSION.SDK_INT<26||app.packageManager.canRequestPackageInstalls()
            }catch(e:java.util.concurrent.CancellationException){throw e}catch(_:Exception){null}else null
            val status=synchronized(startupLock){startupTrusted to
                (startupHeld&&!startupAdmitted&&startupReconcileObservation!=null)}
            val direct=if(status.first)ApacheOriginalUpdateWire.directLatestRoute() else null
            UiObservation(owner.state(),owner.uiAdmission(),consent,status.first,status.second,permission,pending,direct)
        }

        // One attempted navigation per actual foreground/selection, even
        // across Settings root ABA; route capability remains independently required.
        private val permissionAttempt=UpdateSettingsRouteGate.NavigationAttempt()
        suspend fun openInstallPermission(expected:OriginalUpdateOwner.DownloadSelection,activity:MainActivity,
            lease:UpdateSettingsRouteGate.Lease):Boolean=withContext(Dispatchers.Main.immediate){
            val caller=currentCoroutineContext();caller.ensureActive()
            if(factory!==apacheFactory||Build.VERSION.SDK_INT<26||activity.applicationContext!==app||
                !activity.ownsUpdateSettingsLease(lease)||!owner.currentDownloaded(expected)||
                !permissionAttempt.canAttempt(lease,expected))return@withContext false
            val target=try{
                if(app.packageManager.canRequestPackageInstalls())null else AndroidOriginalPermissionSettings.resolve(app)
            }catch(e:java.util.concurrent.CancellationException){throw e}catch(_:Exception){null}
                ?:return@withContext false
            caller.ensureActive()
            if(app.packageManager.canRequestPackageInstalls()||!activity.ownsUpdateSettingsLease(lease)||
                !owner.currentDownloaded(expected)||!permissionAttempt.canAttempt(lease,expected))
                return@withContext false
            caller.ensureActive()
            if(!activity.ownsUpdateSettingsLease(lease))return@withContext false
            // Same exact active selection + current Settings route and official recipient.
            // No permission is changed here; explicit user may return without granting.
            if(!permissionAttempt.reserve(lease,expected))return@withContext false
            try{
                val intent=android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    android.net.Uri.fromParts("package",OriginalUpdateTrust.PACKAGE,null)).setComponent(target.component)
                activity.startActivity(intent)
                true
            }catch(e:java.util.concurrent.CancellationException){throw e}catch(_:Exception){false}
        }
        suspend fun cancelCheck(expected:OriginalUpdateCheckSession.Ticket):Boolean=owner.cancelCheck(expected)
        suspend fun cancelDownload(expected:OriginalUpdateOwner.DownloadSelection):Boolean=owner.cancelDownload(expected)
        suspend fun requestPrepareInstall(expected:OriginalUpdateOwner.DownloadSelection):Boolean=owner.requestPrepareInstall(expected)
        suspend fun requestConfirmInstall(expected:OriginalUpdateOwner.DownloadSelection):Boolean=owner.requestConfirmInstall(expected)
        suspend fun pendingPresentation():OriginalUpdateOwner.PendingPresentation?=withContext(Dispatchers.IO){
            if(factory!==apacheFactory)null else owner.pendingPresentation()
        }
        /** Explicit foreground action only; no UI caller in this slice. */
        suspend fun continuePending(expected:OriginalUpdateOwner.PendingPresentation,activity:MainActivity,
            lease:UpdateSettingsRouteGate.Lease):Boolean=withContext(Dispatchers.Main.immediate){
            val caller=currentCoroutineContext()
            caller.ensureActive()
            if(factory!==apacheFactory||activity.applicationContext!==app||!activity.ownsUpdateSettingsLease(lease))
                return@withContext false
            try{
                val claim=owner.claimPendingLaunch(expected,activity,lease)?:return@withContext false
                // No suspension between owner claim and final actual registry/lease admission.
                val launched=AndroidOriginalInstallerCallback.launchClaimed(claim)
                if(!launched||AndroidOriginalInstallerCallback.cleanupUnconfirmed())owner.quarantinePhysical()
                launched
            }catch(t:Throwable){
                try{owner.quarantinePhysical()}catch(other:Throwable){if(rank(other)>rank(t))throw other}
                throw t
            }
        }
        init {
            ownerRef = OriginalUpdateOwner(scope, Dispatchers.IO, store, System::currentTimeMillis, requiresNativeMarker=factory===apacheFactory) { ticket, gate, installed ->
                // Trusted concrete/fake factory creates one wire for this
                // exact ticket. No stopped singleton may serve a later check.
                val wire = try { factory.create { gate.current(ticket) } }
                    catch (failure: Throwable) {
                        try { ownerRef.quarantinePhysical() } catch (closing: Throwable) {
                            if (rank(closing) > rank(failure)) throw closing
                        }
                        throw failure
                    }
                var primary: Throwable? = null
                try {
                    if (!gate.current(ticket)) null
                    else OriginalBoundedTransport(wire).inspect(ticket, gate, installed.packageName,
                        installed.versionName, installed.versionCode)
                } catch (failure: Throwable) {
                    primary = failure
                    throw failure
                } finally {
                    // Actual worker finally, even when D1 converts ordinary
                    // rejection to null. No after-drain success inferred.
                    var terminal = primary
                    fun record(t: Throwable) {
                        if (terminal == null || rank(t) > rank(terminal!!)) terminal = t
                    }
                    fun quarantine() {
                        try { ownerRef.quarantinePhysical() } catch (t: Throwable) { record(t) }
                    }
                    try { wire.close() } catch (t: Throwable) { record(t); quarantine() }
                    try { if (wire.cleanupUnconfirmed) quarantine() }
                    catch (t: Throwable) { record(t); quarantine() }
                    terminal?.let { throw it }
                }
            }
        }

        private val startupLock=Any()
        private val startupAuthority=OriginalInstallFence.WorkerAuthority()
        private val startupFence=AndroidOriginalInstallFence(app,startupAuthority)
        private var startupAdmitted=false
        private var startupTrusted=false
        private var startupHeld=false
        private var startupReconcileObservation:AndroidOriginalInstallFence.Observation.Present?=null

        /**
         * Future production callers use only this binding. A fresh process
         * sees exact marker Absent once before any request/attempt reservation,
         * then the same physical owner serializes all its marker writes.
         * Fake/debug binding cannot acquire production admission.
         */
        private fun trustedIdentity():OriginalInstallTrust.Identity? =
            AndroidOriginalArchiveInspector.observeInstalled(app)?.takeIf{identity->
                !identity.debuggable&&app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE==0&&
                    identity.signerSha256==listOf(OriginalUpdateTrust.SIGNER)&&identity.packageName==OriginalUpdateTrust.PACKAGE&&
                    identity.versionCode in 1L..2_100_000_000L
            }

        private suspend fun productionIdentity():OriginalUpdateOwner.Installed?=withContext(Dispatchers.IO){
            val caller=currentCoroutineContext()
            caller.ensureActive()
            val admitted=synchronized(startupLock){
                caller.ensureActive()
                if(factory!==apacheFactory||startupHeld)return@synchronized null
                fun hold(){if(!startupHeld){startupHeld=true;owner.quarantinePhysical()}}
                try{
                    val identity=trustedIdentity()
                    if(identity==null){
                        startupTrusted=false
                        hold();return@synchronized null
                    }
                    startupTrusted=true
                    if(!startupAdmitted){
                        val observation=startupFence.observeForStartup(startupAuthority)
                        if(observation!==AndroidOriginalInstallFence.Observation.Absent){
                            if(observation is AndroidOriginalInstallFence.Observation.Present&&
                                startupFence.retainedStartupObservation(startupAuthority,observation)){
                                startupReconcileObservation=observation
                                if(!OriginalInstallFence.restartTargetMatches(observation.record,identity)){
                                    startupReconcileObservation=null
                                    startupFence.releaseStartupObservation(startupAuthority,observation)
                                }
                            }
                            hold();return@synchronized null
                        }
                        startupAdmitted=true
                    }
                    OriginalUpdateOwner.Installed(identity.packageName,identity.versionName,identity.versionCode.toInt())
                }catch(t:Throwable){
                    var terminal=t
                    val retained=startupReconcileObservation;startupReconcileObservation=null
                    if(retained!=null)try{startupFence.releaseStartupObservation(startupAuthority,retained)}
                    catch(other:Throwable){if(rank(other)>rank(terminal))terminal=other}
                    try{hold()}catch(other:Throwable){if(rank(other)>rank(terminal))terminal=other}
                    throw terminal
                }
            }
            caller.ensureActive()
            admitted
        }
        suspend fun productionAvailable():Boolean=productionIdentity()!=null

        /** A later explicit UI may offer only this exact startup verification. */
        suspend fun startupReconciliationPending():Boolean=withContext(Dispatchers.IO){
            synchronized(startupLock){
                factory===apacheFactory&&startupHeld&&!startupAdmitted&&startupReconcileObservation!=null
            }
        }

        /**
         * Explicit one-time fresh-process verification. No new work, no
         * preference changes, no generic process quarantine reset. Even after
         * verified retirement the caller must reopen the app deliberately.
         */
        suspend fun reconcileStartupInstalled():Boolean=withContext(Dispatchers.IO){
            val caller=currentCoroutineContext()
            caller.ensureActive()
            val job=caller[kotlinx.coroutines.Job]?:return@withContext false
            synchronized(startupLock){
                caller.ensureActive()
                if(factory!==apacheFactory||!startupHeld||startupAdmitted)return@synchronized false
                val observation=startupReconcileObservation?:return@synchronized false
                startupReconcileObservation=null
                startupFence.reconcileInstalledStartup(startupAuthority,observation,job)==
                    AndroidOriginalInstallFence.RestartResult.RETIRED
            }
        }
        suspend fun startProduction(trigger:OriginalUpdateCheckPolicy.Trigger):Boolean {
            val installed=productionIdentity()?:return false
            return owner.start(trigger,installed)
        }

        /**
         * Dormant actual D1/D3/D4/D5 delivery and guarded native commit, same
         * exact process owner. No production UI caller, permission request,
         * automatically launched installer or installed-success assertion.
         */
        suspend fun download(expected: OriginalUpdateOwner.CandidateReceipt): Boolean =
            owner.beginDownload(expected) { grant ->
                var inspector: AndroidOriginalArchiveInspector? = null
                var source: OriginalPrivateFileStage.Receipt? = null
                var retirement:OriginalPrivateFileStage.RetirementWitness?=null
                var retirementAttempted=false
                var markerLease:AndroidOriginalInstallFence.Lease?=null
                var stager:AndroidOriginalSessionStager?=null
                var staged:AndroidOriginalSessionStager.StagedReceipt?=null
                var permit:OriginalUpdateOwner.InstallPermit?=null
                var callback:AndroidOriginalInstallerCallback.Registration?=null
                var callbackDrainAttempted=false
                var primary: Throwable? = null
                fun record(t: Throwable) {
                    if (primary == null || rank(t) > rank(primary!!)) primary = t
                }
                fun quarantine() {
                    try { owner.quarantinePhysical() } catch (t: Throwable) { record(t) }
                }
                try {
                    if (!grant.current(grant.selection)) return@beginDownload
                    val wire = try { factory.create { grant.current(grant.selection) } }
                    catch (t: Throwable) { record(t); quarantine(); throw t }
                    try {
                        if (!grant.current(grant.selection)) return@beginDownload
                        val native = AndroidOriginalArchiveInspector(app,grant.selection,grant,
                            OriginalBoundedTransport(wire))
                        inspector = native
                        source = (native.download() as? OriginalPrivateFileStage.Result.Ready)?.receipt
                    } catch (t: Throwable) {
                        record(t)
                        throw t
                    } finally {
                        // Close the exact transport before publishing verified
                        // download eligibility. The owned sealed file remains.
                        try { wire.close() } catch (t: Throwable) { record(t); quarantine() }
                        try { if (wire.cleanupUnconfirmed) quarantine() }
                        catch (t: Throwable) { record(t); quarantine() }
                        primary?.let { throw it }
                    }
                    val native = inspector ?: return@beginDownload
                    val exact = source ?: return@beginDownload
                    if (!grant.current(grant.selection) || native.cleanupUnconfirmed) return@beginDownload
                    val checked = native.verify(exact) ?: return@beginDownload
                    if (native.cleanupUnconfirmed || !grant.accept(exact,checked)) return@beginDownload
                    // Explicit current preparation only. No UI caller;
                    // this is the dormant guarded native actor.
                    if(!grant.awaitPrepare()||!grant.current(grant.selection))return@beginDownload
                    if(Build.VERSION.SDK_INT>=26&&!app.packageManager.canRequestPackageInstalls())return@beginDownload
                    val worker=grant.markerAuthority
                    val fence=AndroidOriginalInstallFence(app,worker)
                    val markerObservation=try{fence.observe(worker)}catch(t:Throwable){quarantine();throw t}
                    if(markerObservation!==AndroidOriginalInstallFence.Observation.Absent){
                        quarantine();return@beginDownload
                    }
                    if(!grant.current(grant.selection))return@beginDownload
                    val target=OriginalInstallFence.from(checked)?:return@beginDownload
                    val initial=OriginalInstallFence.Record(target,OriginalInstallFence.Phase.CREATING)
                    val lease=try{fence.begin(worker,initial)}catch(t:Throwable){quarantine();throw t}
                    if(lease==null){quarantine();return@beginDownload}
                    markerLease=lease
                    val sessionWorker=AndroidOriginalSessionStager(app,native,exact,checked,lease,worker,initial){
                        grant.current(grant.selection)
                    }
                    stager=sessionWorker
                    if(!OriginalUpdateOwner.bindNativeStager(grant,lease,sessionWorker)){
                        quarantine();return@beginDownload
                    }
                    val ready=(sessionWorker.stage() as? AndroidOriginalSessionStager.Result.Ready)?.receipt
                        ?:return@beginDownload
                    staged=ready
                    val prepared=OriginalUpdateOwner.PreparedInstall(ready,ready.created)
                    if(!grant.publishStaged(prepared)||!grant.awaitConfirm())return@beginDownload
                    if(sessionWorker.verifyBeforeRetirement(ready)!=checked)return@beginDownload
                    retirementAttempted=true
                    val retiredSource=native.retireVerified(exact)
                    if(retiredSource==null){quarantine();return@beginDownload}
                    retirement=retiredSource
                    val retired=lease.markSourceRetired(worker,ready.created,retiredSource,
                        ready.created.record.copy(phase=OriginalInstallFence.Phase.SOURCE_RETIRED))
                    if(retired==null){quarantine();return@beginDownload}
                    if(sessionWorker.verifyAfterRetirement(ready,retired)!=checked)return@beginDownload
                    val reservation=lease.reserveCommit(worker,retired,
                        retired.record.copy(phase=OriginalInstallFence.Phase.COMMIT_RESERVED))
                    if(reservation==null){quarantine();return@beginDownload}
                    val fresh=sessionWorker.verifyAfterRetirement(ready,retired)?:return@beginDownload
                    val exactPermit=grant.reserveInstall(prepared,reservation,fresh)?:return@beginDownload
                    permit=exactPermit
                    // No UI currently invokes this actor. The only native
                    // callback address is bound to the exact live grant,
                    // permit and concrete stager; no arbitrary IntentSender.
                    val registration=AndroidOriginalInstallerCallback.register(app,grant,exactPermit,sessionWorker)
                    if(registration==null){
                        if(AndroidOriginalInstallerCallback.cleanupUnconfirmed())quarantine()
                        return@beginDownload
                    }
                    callback=registration
                    val committed=sessionWorker.commit(exactPermit,registration,grant)
                    if(committed==AndroidOriginalSessionStager.CommitResult.NOT_ADMITTED)return@beginDownload
                    // Actual commit function/gate finally returned. Registry
                    // independently consumes only its concrete actual report.
                    callbackDrainAttempted=true
                    val admitted=AndroidOriginalInstallerCallback.nativeCommitReturned(registration,sessionWorker)
                    if(!admitted||committed!=AndroidOriginalSessionStager.CommitResult.ATTEMPTED_WAIT){
                        quarantine();return@beginDownload
                    }
                    // Same physical actor remains live through pending user's
                    // explicit decision, then exact terminal registry retirement.
                    if(!AndroidOriginalInstallerCallback.awaitTerminal(registration,sessionWorker)||
                        !AndroidOriginalInstallerCallback.retireReported(registration,sessionWorker)||
                        !owner.recordNativeReported(grant,registration))quarantine()
                    if(AndroidOriginalInstallerCallback.cleanupUnconfirmed())quarantine()
                } catch (t: Throwable) {
                    record(t)
                    throw t
                } finally {
                    val worker=grant.markerAuthority
                    val sessionWorker=stager
                    val ready=staged
                    val attemptedCommit=sessionWorker?.commitWasAttempted==true
                    var callbackClean=true
                    val registration=callback
                    if(attemptedCommit&&registration!=null&&sessionWorker!=null&&!callbackDrainAttempted){
                        callbackDrainAttempted=true
                        try{if(!AndroidOriginalInstallerCallback.nativeCommitReturned(registration,sessionWorker))quarantine()}
                        catch(t:Throwable){record(t);quarantine()}
                    }
                    if(!attemptedCommit&&registration!=null)try{
                        callbackClean=AndroidOriginalInstallerCallback.discardReserved(registration)
                        if(!callbackClean)quarantine()
                    }catch(t:Throwable){callbackClean=false;record(t);quarantine()}
                    try{if(AndroidOriginalInstallerCallback.cleanupUnconfirmed()){callbackClean=false;quarantine()}}
                    catch(t:Throwable){callbackClean=false;record(t);quarantine()}
                    var cleanup:AndroidOriginalSessionStager.CleanupWitness?=null
                    if(sessionWorker!=null){
                        if(!attemptedCommit&&ready!=null)try{
                            val discarded=sessionWorker.discard(ready)
                            if(discarded !is AndroidOriginalSessionStager.Result.Discarded||!discarded.cleanupVerified)
                                quarantine()
                        }catch(t:Throwable){record(t);quarantine()}
                        if(!attemptedCommit)try{cleanup=sessionWorker.takeCleanupWitness()}catch(t:Throwable){record(t);quarantine()}
                        try{observePhysicalCleanup(sessionWorker)}catch(t:Throwable){record(t);quarantine()}
                    }
                    val native = inspector
                    val exact = source
                    if (native != null) {
                        if(exact!=null&&!retirementAttempted){
                            retirementAttempted=true
                            try{retirement=native.retireVerified(exact);if(retirement==null)quarantine()}
                            catch(t:Throwable){record(t);quarantine()}
                        }
                        if(exact!=null&&retirement==null)quarantine()
                        try { observePhysicalCleanup(native) }
                        catch (t: Throwable) { record(t); quarantine() }
                    }
                    val lease=markerLease
                    if(lease!=null&&attemptedCommit){
                        // COMMIT_RESERVED and source-retired witness must
                        // survive any reported/unknown OS result, process
                        // death or consent revoke. Never precommit clear.
                        if(sessionWorker?.markerCloseWasAttempted!=true)try{
                            if(!lease.close(worker))quarantine()
                        }catch(t:Throwable){record(t);quarantine()}
                        try{if(lease.cleanupUnconfirmed(worker))quarantine()}
                        catch(t:Throwable){record(t);quarantine()}
                    }else if(lease!=null){
                        var cleared:OriginalInstallFence.ClearedBeforeCommit?=null
                        val retiredSource=retirement
                        val nativeCleanup=cleanup
                        if(callbackClean&&retiredSource!=null&&nativeCleanup!=null)try{
                            cleared=lease.clearBeforeCommit(worker,nativeCleanup,retiredSource)
                        }catch(t:Throwable){record(t);quarantine()}
                        if(cleared==null){
                            quarantine()
                            // Descriptor-only abandonment; if clear already
                            // attempted close, no descriptor is reused/reclosed.
                            try{lease.close(worker)}catch(t:Throwable){record(t);quarantine()}
                        }else{
                            val exactPermit=permit
                            try{if(exactPermit!=null&&!grant.reconcileBeforeCommit(exactPermit,cleared))quarantine()}
                            catch(t:Throwable){record(t);quarantine()}
                        }
                        try{if(lease.cleanupUnconfirmed(worker))quarantine()}
                        catch(t:Throwable){record(t);quarantine()}
                    }
                    primary?.let { throw it }
                }
            }

        private fun rank(t: Throwable): Int = when (t) {
            is Error -> 3
            is java.util.concurrent.CancellationException -> 2
            else -> 1
        }

        /**
         * Future owned physical task must call the corresponding observer in
         * finally after its actual drain, even if a protocol returns null or
         * cancellation/fatal escapes. This is a one-way refusal, not authority.
         */
        fun observePhysicalCleanup(inspector: AndroidOriginalArchiveInspector) {
            if (inspector.cleanupUnconfirmed) owner.quarantinePhysical()
        }
        fun observePhysicalCleanup(stager: AndroidOriginalSessionStager) {
            if (stager.cleanupUnconfirmed) owner.quarantinePhysical()
        }
        fun observePhysicalCleanup(wire: ApacheOriginalUpdateWire) {
            if (wire.cleanupUnconfirmed) owner.quarantinePhysical()
        }

        suspend fun observed(): OriginalUpdateCheckPolicy.Observed = withContext(Dispatchers.IO) {
            OriginalUpdateCheckPolicy.observe(store.snapshot())
        }
    }

    /**
     * Binding is deliberately inactive: no production caller. Future activation
     * binds only the reviewed singleton factory, never User/Activity-provided
     * transport. Each exact check creates a fresh owned wire. No different
     * factory or new owner can replace a process instance.
     */
    fun bindProduction(context:Context):Bound=bindExact(context,apacheFactory)

    /** Exact test factory only, no production owner accessor. */
    internal class SyntheticBinding internal constructor(val owner:OriginalUpdateOwner,private val bound:Bound){
        suspend fun observed():OriginalUpdateCheckPolicy.Observed=bound.observed()
    }
    fun bindForSyntheticTest(context:Context,factory:CheckWireFactory):SyntheticBinding {
        check(factory!==apacheFactory&&
            (context.applicationContext.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0)
        val bound=bindExact(context,factory)
        return SyntheticBinding(bound.syntheticOwner(factory)?:error("Synthetic binding refused"),bound)
    }

    private fun bindExact(context: Context, factory: CheckWireFactory): Bound = synchronized(lock) {
        val app = context.applicationContext
        check(app.packageName == OriginalUpdateTrust.PACKAGE)
        val old = instance
        if (old != null) {
            check(old.matchesFactory(factory))
            return@synchronized old
        }
        val prefs = app.getSharedPreferences(OriginalUpdateCheckPolicy.PREF, Context.MODE_PRIVATE)
        Bound(factory, LegacyStore(prefs), app).also { instance = it }
    }

    internal class LegacyStore internal constructor(
        private val prefs: SharedPreferences
    ) : OriginalUpdateOwner.Store {
        private val lock = Any()

        // Copy only both exact legacy keys, including absent and wrong types.
        // Do not normalize malformed preferences or touch unrelated keys.
        override fun snapshot(): Map<String, Any?> = synchronized(lock) { snapshotLocked() }

        private fun snapshotLocked(): Map<String, Any?> {
            val all = prefs.all
            val result = LinkedHashMap<String, Any?>(2)
            for (key in listOf(OriginalUpdateCheckPolicy.ENABLED, OriginalUpdateCheckPolicy.LAST_CHECK)) {
                if (all.containsKey(key)) result[key] = all[key]
            }
            return result
        }

        override fun compareAndCommit(
            expected: OriginalUpdateCheckPolicy.Observed,
            mutation: OriginalUpdateOwner.Mutation
        ): OriginalUpdateOwner.Commit = synchronized(lock) {
            val actual = OriginalUpdateCheckPolicy.observe(snapshotLocked())
            if (!actual.validLast || actual.consent == OriginalUpdateCheckPolicy.Consent.INVALID ||
                expected != actual) return@synchronized OriginalUpdateOwner.Commit.CONFLICT
            val editor = prefs.edit()
            val wanted = when (mutation) {
                is OriginalUpdateOwner.Mutation.ReserveAttempt -> {
                    if (actual.consent != OriginalUpdateCheckPolicy.Consent.ALLOWED ||
                        mutation.last <= 0 || mutation.last < (actual.last ?: 0L))
                        return@synchronized OriginalUpdateOwner.Commit.CONFLICT
                    editor.putLong(OriginalUpdateCheckPolicy.LAST_CHECK, mutation.last)
                    actual.copy(last = mutation.last)
                }
                is OriginalUpdateOwner.Mutation.SetConsent -> {
                    editor.putBoolean(OriginalUpdateCheckPolicy.ENABLED, mutation.enabled)
                    actual.copy(consent = if (mutation.enabled)
                        OriginalUpdateCheckPolicy.Consent.ALLOWED else OriginalUpdateCheckPolicy.Consent.DENIED)
                }
            }
            // commit is synchronous here, on the owner's worker. Even false
            // may update in-process memory. Never infer durable success from it.
            if (!editor.commit()) return@synchronized OriginalUpdateOwner.Commit.UNVERIFIED
            val fresh = OriginalUpdateCheckPolicy.observe(snapshotLocked())
            if (fresh == wanted) OriginalUpdateOwner.Commit.DURABLE
            else OriginalUpdateOwner.Commit.UNVERIFIED
        }
    }
}
