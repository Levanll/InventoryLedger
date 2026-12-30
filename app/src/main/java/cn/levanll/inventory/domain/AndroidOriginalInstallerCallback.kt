package cn.levanll.inventory.domain

import android.Manifest
import cn.levanll.inventory.MainActivity
import cn.levanll.inventory.ui.UpdateSettingsRouteGate
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.UserHandle
import java.security.SecureRandom
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext

/** Dormant callback boundary; no production UI caller, raw external
 * IntentSender exposure, Activity launch, persisted nonce or restart clear.
 * Exact native stager alone claims the sender for its sole call. */
internal object AndroidOriginalInstallerCallback {
    private const val ACTION="cn.levanll.inventory.action.ORIGINAL_INSTALL_STATUS"
    private const val PRE_APPROVAL="android.content.pm.extra.PRE_APPROVAL"
    private const val LEGACY_STATUS="android.content.pm.extra.LEGACY_STATUS"
    private val packagePattern=Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")
    private val activityPattern=Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
    private val noncePattern=Regex("[0-9a-f]{64}")
    private val lock=Any()
    internal fun expectedAction(sdk:Int):String?=when(sdk){
        in 24..28->"android.content.pm.action.CONFIRM_PERMISSIONS"
        in 29..34->"android.content.pm.action.CONFIRM_INSTALL"
        else->null
    }
    private fun packageName(value:String?):Boolean=
        value!=null&&value.length in 3..255&&packagePattern.matches(value)
    private fun exactApp(app:Context):Boolean=app.packageName==OriginalUpdateTrust.PACKAGE&&
        app.applicationInfo.uid==Process.myUid()
    private fun nonce():String=ByteArray(32).also{SecureRandom().nextBytes(it)}
        .joinToString(""){ "%02x".format(it.toInt() and 255) }

    /** Exact capability address. Component already pins original package;
     * no redundant package field or mutable caller extras. */
    internal class Address private constructor(val id:Int,val nonce:String) {
        val component=ComponentName(OriginalUpdateTrust.PACKAGE,
            OriginalInstallerStatusReceiver::class.java.name)
        val uri:Uri=Uri.parse("inventory-original-install://status/$nonce")
        fun baseIntent():Intent=Intent(ACTION).setComponent(component).setData(uri)
        companion object {
            fun create(id:Int,nonce:String):Address?=
                if(id>0&&noncePattern.matches(nonce))Address(id,nonce) else null
        }
    }
    internal class Registration internal constructor(
        internal val permit:OriginalUpdateOwner.InstallPermit,
        internal val gate:OriginalInstallerCallbackGate,
        internal val address:Address,
        internal val issuer:AndroidOriginalSessionStager,
        internal val grant:OriginalUpdateOwner.DownloadGrant,
        internal val job:Job
    )
    /** PI is only inside registry-owned object, never candidate-provided or
     * exposed to a caller. Cancellation is serialized here. */
    private class Owned(val registration:Registration,val pending:PendingIntent) {
        var cancelAttempted=false
        var prepared:PreparedSender?=null
        var preparedValue:IntentSender?=null
        var claimed=false
        var claim:OriginalInstallerCallbackGate.NativeClaim?=null
        var senderConsumed=false
        var returned=false
        var callAccepted=false
        var handleDrained=false
        var preparedPending:PreparedPending?=null
        var launchClaim:LaunchClaim?=null
        val terminal=CompletableDeferred<Unit>()
    }
    private var active:Owned?=null
    private class RetiredReport(val registration:Registration,val terminal:OriginalInstallerCallbackGate.Terminal)
    private var retiredReport:RetiredReport?=null
    private var physicalUnconfirmed=false
    fun cleanupUnconfirmed():Boolean=synchronized(lock){physicalUnconfirmed}

    private fun rank(t:Throwable)=when(t){is Error->3;is CancellationException->2;else->1}
    private fun higher(a:Throwable,b:Throwable):Throwable=if(rank(b)>rank(a))b else a
    private fun cancelOwned(exact:Owned):Boolean {
        if(active!==exact||exact.cancelAttempted||exact.claimed||!exact.registration.gate.retireReservedNoCall())return false
        exact.cancelAttempted=true
        exact.prepared=null
        exact.preparedValue=null
        try{exact.pending.cancel()}catch(t:Throwable){
            physicalUnconfirmed=true
            if(t is Error||t is CancellationException)throw t
            return false
        }
        active=null
        return true
    }

    suspend fun register(context:Context,grant:OriginalUpdateOwner.DownloadGrant,
        permit:OriginalUpdateOwner.InstallPermit,issuer:AndroidOriginalSessionStager):Registration? {
        if(!OriginalUpdateOwner.hasConcreteIssuer(grant))return null
        val app=context.applicationContext
        val job=currentCoroutineContext()[Job]?:return null
        if(!job.isActive)return null
        val sdk=Build.VERSION.SDK_INT
        val original=permit.prepared.staged.checked.installed
        if(!exactApp(app)||expectedAction(sdk)==null||original.debuggable||
            original.signerSha256!=listOf(OriginalUpdateTrust.SIGNER)||
            AndroidOriginalArchiveInspector.observeInstalled(app)!=original||!issuer.canRegisterCommit(permit))return null
        val address=Address.create(permit.reservation.record.session?.id?:return null,nonce())?:return null
        // Owner lock first; no owner calls inside registry lock.
        val gate=OriginalUpdateOwner.registerNativeCallback(grant,permit,issuer,job,address.nonce,sdk)?:return null
        return synchronized(lock){
            if(active!=null||retiredReport!=null){physicalUnconfirmed=true;return@synchronized null}
            if(!job.isActive||physicalUnconfirmed||gate.state()!==OriginalInstallerCallbackGate.State.Reserved)return@synchronized null
            val flags=if(sdk>=31)PendingIntent.FLAG_MUTABLE else 0
            val pi=try{PendingIntent.getBroadcast(app,0,address.baseIntent(),flags)}catch(t:Throwable){
                physicalUnconfirmed=true
                gate.malformed(address.id,address.nonce)
                if(t is Error||t is CancellationException)throw t
                return@synchronized null
            }
            if(pi==null){physicalUnconfirmed=true;gate.malformed(address.id,address.nonce);return@synchronized null}
            // Physical acquisition already occurred: even wrapper failure
            // must retain uncertainty and only attempt exact unused PI cancel once.
            val exact=try{Owned(Registration(permit,gate,address,issuer,grant,job),pi)}catch(failure:Throwable){
                physicalUnconfirmed=true
                var terminal=failure
                if(gate.retireReservedNoCall())try{pi.cancel()}catch(closing:Throwable){terminal=higher(terminal,closing)}
                if(terminal is Error||terminal is CancellationException)throw terminal
                return@synchronized null
            }
            active=exact
            if(!job.isActive||gate.state()!==OriginalInstallerCallbackGate.State.Reserved){
                // Atomic no-call retirement competes with beginCommit;
                // never cancel if a call could already have started.
                if(!cancelOwned(exact))physicalUnconfirmed=true
                return@synchronized null
            }
            exact.registration
        }
    }
    fun discardReserved(expected:Registration):Boolean=synchronized(lock){
        val exact=active?:return@synchronized false
        if(exact.registration!==expected)return@synchronized false
        cancelOwned(exact)
    }


    /** Opaque prepared sender identity; actual value remains registry-owned. */
    internal class PreparedSender internal constructor(internal val registration:Registration)

    /** Potentially blocking sender retrieval does NOT begin commit. */
    internal fun prepareNativeSender(expected:Registration,permit:OriginalUpdateOwner.InstallPermit,
        issuer:AndroidOriginalSessionStager):PreparedSender?=synchronized(lock){
        val exact=active?:return@synchronized null
        if(physicalUnconfirmed||exact.registration!==expected||expected.permit!==permit||
            expected.issuer!==issuer||exact.prepared!=null||exact.claimed||exact.cancelAttempted||
            expected.gate.state()!==OriginalInstallerCallbackGate.State.Reserved)return@synchronized null
        val sender=try{exact.pending.intentSender}catch(t:Throwable){
            physicalUnconfirmed=true
            expected.gate.malformed(expected.address.id,expected.address.nonce)
            if(t is Error||t is CancellationException)throw t
            return@synchronized null
        }
        if(sender==null){physicalUnconfirmed=true;expected.gate.malformed(expected.address.id,expected.address.nonce);return@synchronized null}
        if(expected.gate.state()!==OriginalInstallerCallbackGate.State.Reserved)return@synchronized null
        val prepared=try{PreparedSender(expected)}catch(t:Throwable){
            physicalUnconfirmed=true
            if(t is Error||t is CancellationException)throw t
            return@synchronized null
        }
        exact.prepared=prepared
        exact.preparedValue=sender
        prepared
    }

    /**
     * Only the original owner under its exact actor lock may claim after
     * fresh current Job/consent recheck following sender retrieval. No owner
     * call inside registry lock; actual gate reads Job.isActive at begin.
     */
    internal fun claimPreparedForOwner(expected:Registration,prepared:PreparedSender,
        permit:OriginalUpdateOwner.InstallPermit,job:Job):OriginalInstallerCallbackGate.NativeClaim?=synchronized(lock){
        val exact=active?:return@synchronized null
        if(physicalUnconfirmed||exact.registration!==expected||expected.permit!==permit||
            prepared.registration!==expected||exact.prepared!==prepared||expected.job!==job||
            exact.claimed||exact.cancelAttempted||exact.preparedValue==null)return@synchronized null
        val claim=expected.gate.beginCommitForActiveJob(job)?:return@synchronized null
        exact.claimed=true
        exact.claim=claim
        exact.prepared=null
        claim
    }

    /**
     * Independent actual registry consumption. A grant callback can return
     * only an opaque token, never a raw sender. Matching fields/constructed
     * token, wrong grant/issuer/permit, stale or duplicate cannot release PI.
     */
    internal fun consumeClaimedForNative(expected:Registration,permit:OriginalUpdateOwner.InstallPermit,
        issuer:AndroidOriginalSessionStager,grant:OriginalUpdateOwner.DownloadGrant,
        claim:OriginalInstallerCallbackGate.NativeClaim):IntentSender?=synchronized(lock){
        val exact=active?:return@synchronized null
        if(physicalUnconfirmed||exact.registration!==expected||expected.permit!==permit||
            expected.issuer!==issuer||expected.grant!==grant||!exact.claimed||
            exact.claim!==claim||exact.senderConsumed||exact.cancelAttempted)return@synchronized null
        val sender=exact.preparedValue?:return@synchronized null
        if(!expected.gate.consumeNativeClaim(claim))return@synchronized null
        exact.senderConsumed=true
        exact.claim=null
        exact.preparedValue=null
        sender
    }

    /** Publish only after the one native call, exact Session handle close and retained marker descriptor close. */
    internal fun nativeCommitReturned(expected:Registration,issuer:AndroidOriginalSessionStager):Boolean=synchronized(lock){
        val exact=active?:return@synchronized false
        if(exact.registration!==expected||expected.issuer!==issuer||!exact.claimed||!exact.senderConsumed||exact.returned)
            return@synchronized false
        // Independently consume the concrete issuer's actual exact report.
        // It cannot be taken while the commit gate is still in its finally.
        val proof=issuer.takeCommitDrain(expected)?:return@synchronized false
        exact.returned=true
        exact.callAccepted=proof.accepted
        exact.handleDrained=proof.drained
        val admitted=expected.gate.commitReturned(proof.accepted,proof.drained)
        signalTerminal(exact)
        admitted
    }

    /** Opaque actual prepared target; exact registry retention required. */
    internal class PreparedPending internal constructor(internal val registration:Registration,
        internal val pending:OriginalInstallerCallbackGate.PendingAction,
        internal val activity:MainActivity,internal val lease:UpdateSettingsRouteGate.Lease,
        internal val fresh:OriginalInstallerCallbackGate.PrivilegedAction)
    internal class LaunchClaim internal constructor(internal val prepared:PreparedPending,internal val callerJob:Job)

    private fun foreground(activity:MainActivity,lease:UpdateSettingsRouteGate.Lease):Boolean=
        exactApp(activity.applicationContext)&&activity.applicationContext===activity.application&&
            activity.ownsUpdateSettingsLease(lease)

    /** Registry lock only, actual owner already holds its own gate. */
    private fun exactPending(grant:OriginalUpdateOwner.DownloadGrant,permit:OriginalUpdateOwner.InstallPermit,
        issuer:AndroidOriginalSessionStager,job:Job,gate:OriginalInstallerCallbackGate):Owned? {
        val exact=active?:return null
        val registration=exact.registration
        return exact.takeIf{
            !physicalUnconfirmed&&job.isActive&&registration.grant===grant&&registration.permit===permit&&
                registration.issuer===issuer&&registration.job===job&&registration.gate===gate&&
                exact.claimed&&exact.senderConsumed&&exact.returned&&exact.callAccepted&&exact.handleDrained&&
                !exact.cancelAttempted
        }
    }

    internal fun pendingForOwner(grant:OriginalUpdateOwner.DownloadGrant,permit:OriginalUpdateOwner.InstallPermit,
        issuer:AndroidOriginalSessionStager,job:Job,gate:OriginalInstallerCallbackGate):
        OriginalInstallerCallbackGate.PendingAction?=synchronized(lock){
        val exact=exactPending(grant,permit,issuer,job,gate)?:return@synchronized null
        if(exact.preparedPending!=null||exact.launchClaim!=null)return@synchronized null
        (gate.state() as? OriginalInstallerCallbackGate.State.Pending)?.exact
    }

    /** Actual fresh PM recheck, no caller-provided identity or raw Intent. */
    internal fun preparePendingForOwner(grant:OriginalUpdateOwner.DownloadGrant,
        permit:OriginalUpdateOwner.InstallPermit,issuer:AndroidOriginalSessionStager,job:Job,
        gate:OriginalInstallerCallbackGate,pending:OriginalInstallerCallbackGate.PendingAction,
        activity:MainActivity,lease:UpdateSettingsRouteGate.Lease):PreparedPending?=synchronized(lock){
        val exact=exactPending(grant,permit,issuer,job,gate)?:return@synchronized null
        if(exact.preparedPending!=null||exact.launchClaim!=null||
            (gate.state() as? OriginalInstallerCallbackGate.State.Pending)?.exact!==pending||
            !foreground(activity,lease))return@synchronized null
        val id=pending.identity
        val fresh=try{resolve(activity.applicationContext,PendingRequest(id.action,id.packageName,id.sessionId))}
        catch(t:Throwable){
            gate.malformed(exact.registration.address.id,exact.registration.address.nonce)
            signalTerminal(exact)
            if(t is Error||t is CancellationException)throw t
            return@synchronized null
        }
        if(exactPending(grant,permit,issuer,job,gate)!==exact||
            (gate.state() as? OriginalInstallerCallbackGate.State.Pending)?.exact!==pending||
            !foreground(activity,lease))return@synchronized null
        if(fresh==null||fresh!=id){
            gate.malformed(exact.registration.address.id,exact.registration.address.nonce)
            signalTerminal(exact)
            return@synchronized null
        }
        PreparedPending(exact.registration,pending,activity,lease,fresh).also{exact.preparedPending=it}
    }

    /** Abandon only an unused preparation, never an attempted launch. */
    internal fun discardPreparedPending(expected:PreparedPending):Boolean=synchronized(lock){
        val exact=active?:return@synchronized false
        if(exact.preparedPending!==expected||exact.registration!==expected.registration)return@synchronized false
        exact.preparedPending=null
        true
    }

    /** Owner rechecks persisted consent/Job after PM calls, then claims once. */
    internal fun claimPreparedPending(grant:OriginalUpdateOwner.DownloadGrant,
        permit:OriginalUpdateOwner.InstallPermit,issuer:AndroidOriginalSessionStager,job:Job,
        gate:OriginalInstallerCallbackGate,expected:PreparedPending,callerJob:Job):LaunchClaim?=synchronized(lock){
        val exact=exactPending(grant,permit,issuer,job,gate)?:return@synchronized null
        if(exact.preparedPending!==expected||exact.registration!==expected.registration||
            exact.launchClaim!=null||!foreground(expected.activity,expected.lease)||
            (gate.state() as? OriginalInstallerCallbackGate.State.Pending)?.exact!==expected.pending)
            return@synchronized null
        val claim=LaunchClaim(expected,callerJob)
        if(gate.consumePendingForActiveJobs(expected.pending,expected.fresh,job,callerJob)==null)return@synchronized null
        exact.preparedPending=null
        exact.launchClaim=claim
        claim
    }

    /**
     * Exact native one-shot explicit foreground launch. No owner lock during
     * startActivity, no caller launcher or raw Intent. After the final registry
     * admission a concurrent revoke can race; never replay it.
     */
    internal suspend fun launchClaimed(expected:LaunchClaim):Boolean {
        val callerJob=currentCoroutineContext()[Job]
        val exact=synchronized(lock){
            val current=active?:return@synchronized null
            val prepared=expected.prepared
            val registration=current.registration
            if(current.launchClaim!==expected||registration!==prepared.registration)return@synchronized null
            current.launchClaim=null
            if(physicalUnconfirmed||!OriginalInstallerCallbackGate.sameActiveJob(expected.callerJob,callerJob)||
                !registration.job.isActive||current.cancelAttempted||
                !current.returned||!current.callAccepted||!current.handleDrained||
                registration.gate.state()!==OriginalInstallerCallbackGate.State.PendingLaunched||
                !foreground(prepared.activity,prepared.lease)){
                registration.gate.malformed(registration.address.id,registration.address.nonce)
                signalTerminal(current)
                return@synchronized null
            }
            current
        }?:return false
        val prepared=expected.prepared
        try{
            val id=prepared.fresh
            val intent=Intent(id.action).setComponent(ComponentName(id.packageName,id.activityName))
                .putExtra(PackageInstaller.EXTRA_SESSION_ID,id.sessionId)
            prepared.activity.startActivity(intent)
            return true
        }catch(t:Throwable){
            synchronized(lock){
                physicalUnconfirmed=true
                exact.registration.gate.malformed(exact.registration.address.id,exact.registration.address.nonce)
                signalTerminal(exact)
            }
            if(t is Error||t is CancellationException)throw t
            return false
        }
    }

    /** Registry lock only. Synchronous status before the call/close drain
     * deliberately does not wake the physical actor. */
    private fun signalTerminal(exact:Owned){
        if(active!==exact||!exact.returned)return
        val state=exact.registration.gate.state()
        if(state is OriginalInstallerCallbackGate.State.Reported||state===OriginalInstallerCallbackGate.State.Hold||
            state===OriginalInstallerCallbackGate.State.Detached)exact.terminal.complete(Unit)
    }

    /** Same physical worker stays reserved through pending/deferred status;
     * owner revoke cancels its wait, not the already attempted OS call. */
    internal suspend fun awaitTerminal(expected:Registration,issuer:AndroidOriginalSessionStager):Boolean {
        val exact=synchronized(lock){
            active?.takeIf{it.registration===expected&&expected.issuer===issuer&&it.returned&&
                it.callAccepted&&it.handleDrained}
        }?:return false
        exact.terminal.await()
        return synchronized(lock){active===exact&&expected.gate.state() is OriginalInstallerCallbackGate.State.Reported}
    }

    /** Exact post-call reported state only. Cancelling the owned PI is not
     * Session abandon, installed success, durable marker clear or retry. */
    internal fun retireReported(expected:Registration,issuer:AndroidOriginalSessionStager):Boolean=synchronized(lock){
        val exact=active?:return@synchronized false
        if(exact.registration!==expected||expected.issuer!==issuer||!exact.claimed||!exact.returned||
            !exact.callAccepted||!exact.handleDrained||exact.cancelAttempted||
            expected.gate.state() !is OriginalInstallerCallbackGate.State.Reported||retiredReport!=null)return@synchronized false
        val state=expected.gate.state() as? OriginalInstallerCallbackGate.State.Reported?:return@synchronized false
        val report=RetiredReport(expected,state.terminal)
        exact.cancelAttempted=true
        try{exact.pending.cancel()}catch(t:Throwable){
            physicalUnconfirmed=true
            if(t is Error||t is CancellationException)throw t
            return@synchronized false
        }
        retiredReport=report
        active=null
        true
    }

    /** Exact private reported status only, consumed once by its same real owner. */
    internal fun takeRetiredReportForOwner(expected:Registration,grant:OriginalUpdateOwner.DownloadGrant,
        permit:OriginalUpdateOwner.InstallPermit,issuer:AndroidOriginalSessionStager,job:Job):OriginalInstallerCallbackGate.Terminal?=
        synchronized(lock){
            val report=retiredReport?:return@synchronized null
            if(physicalUnconfirmed||report.registration!==expected||expected.grant!==grant||expected.permit!==permit||
                expected.issuer!==issuer||expected.job!==job||!job.isActive||
                expected.gate.state() !is OriginalInstallerCallbackGate.State.Reported)return@synchronized null
            retiredReport=null
            report.terminal
        }

    internal class PendingRequest internal constructor(val action:String,val recipientPackage:String,val id:Int)
    internal sealed interface Observation {
        class Pending(val request:PendingRequest):Observation
        class Finished(val status:Int):Observation
    }
    @Suppress("DEPRECATION")
    private fun exactExtra(bundle:android.os.Bundle,key:String):Any?=bundle.get(key)
    @Suppress("DEPRECATION")
    private fun nested(intent:Intent):Intent?=
        if(Build.VERSION.SDK_INT>=33)intent.getParcelableExtra(Intent.EXTRA_INTENT,Intent::class.java)
        else intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
    private fun outerShape(address:Address,intent:Intent):Boolean=
        intent.component==address.component&&intent.action==ACTION&&intent.data==address.uri&&
        intent.`package`==null&&intent.type==null&&intent.selector==null&&intent.clipData==null&&
        intent.sourceBounds==null&&intent.categories.isNullOrEmpty()&&intent.flags==0

    /** Closed bounded normal status shape. Unknown delivery flags/API/fields
     * deliberately HOLD; actual PendingIntent delivery is still unverified. */
    internal fun decode(address:Address,intent:Intent):Observation? {
        try{
            val sdk=Build.VERSION.SDK_INT
            val action=expectedAction(sdk)?:return null
            if(!outerShape(address,intent))return null
            val extras=intent.extras?:return null
            if(extras.size() !in 2..8)return null
            val id=exactExtra(extras,PackageInstaller.EXTRA_SESSION_ID) as? Int?:return null
            val status=exactExtra(extras,PackageInstaller.EXTRA_STATUS) as? Int?:return null
            if(id!=address.id)return null
            val keys=extras.keySet()
            val common=setOf(PackageInstaller.EXTRA_SESSION_ID,PackageInstaller.EXTRA_STATUS)
            val pre=if(PRE_APPROVAL in keys){
                if(sdk!=34||(exactExtra(extras,PRE_APPROVAL) as? Boolean)!=false)return null
                setOf(PRE_APPROVAL)
            }else emptySet()
            if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
                if(keys!=common+Intent.EXTRA_INTENT+pre)return null
                val nested=nested(intent)?:return null
                val recipient=nested.`package`?:return null
                if(nested.action!=action||!packageName(recipient)||recipient==OriginalUpdateTrust.PACKAGE||
                    nested.component!=null||nested.selector!=null||nested.data!=null||nested.type!=null||
                    nested.clipData!=null||nested.sourceBounds!=null||!nested.categories.isNullOrEmpty()||nested.flags!=0)
                    return null
                val fields=nested.extras?:return null
                if(fields.size()!=1||fields.keySet()!=setOf(PackageInstaller.EXTRA_SESSION_ID)||
                    (exactExtra(fields,PackageInstaller.EXTRA_SESSION_ID) as? Int)!=id)return null
                return Observation.Pending(PendingRequest(action,recipient,id))
            }
            if(status !in 0..7&&(status!=PackageInstaller.STATUS_FAILURE_TIMEOUT||sdk!=34))return null
            val required=common+PackageInstaller.EXTRA_PACKAGE_NAME
            val allowed=required+pre+setOf(PackageInstaller.EXTRA_STATUS_MESSAGE,LEGACY_STATUS,
                PackageInstaller.EXTRA_OTHER_PACKAGE_NAME,PackageInstaller.EXTRA_STORAGE_PATH)
            if(!keys.containsAll(required)||keys.any{it !in allowed})return null
            if((exactExtra(extras,PackageInstaller.EXTRA_PACKAGE_NAME) as? String)!=OriginalUpdateTrust.PACKAGE)return null
            if(PackageInstaller.EXTRA_STATUS_MESSAGE in keys){
                val message=exactExtra(extras,PackageInstaller.EXTRA_STATUS_MESSAGE) as? String?:return null
                if(message.length>2048)return null
            }
            if(LEGACY_STATUS in keys&&exactExtra(extras,LEGACY_STATUS) !is Int)return null
            if(PackageInstaller.EXTRA_OTHER_PACKAGE_NAME in keys){
                if(status==PackageInstaller.STATUS_SUCCESS||!packageName(
                    exactExtra(extras,PackageInstaller.EXTRA_OTHER_PACKAGE_NAME) as? String))return null
            }
            if(PackageInstaller.EXTRA_STORAGE_PATH in keys){
                val ignored=exactExtra(extras,PackageInstaller.EXTRA_STORAGE_PATH) as? String?:return null
                if(status!=PackageInstaller.STATUS_FAILURE_STORAGE||ignored.length>1024)return null
            }
            return Observation.Finished(status)
        }catch(e:CancellationException){throw e}catch(_:Exception){return null}
    }

    /** Exact current private receiver only. No owner call while registry
     * held; stale gate is detached before registry replacement. */
    fun receive(context:Context,intent:Intent) {
        val app=context.applicationContext
        if(!exactApp(app))return
        val exact=synchronized(lock){active}?:return
        val r=exact.registration
        val address=r.address
        if(intent.data!=address.uri)return
        try{captureExactCurrent(r.gate,address.id,address.nonce){
            if(r.gate.state()===OriginalInstallerCallbackGate.State.Reserved){
                r.gate.malformed(address.id,address.nonce);return@captureExactCurrent
            }
            when(val decoded=decode(address,intent)){
                is Observation.Pending->{
                    val target=resolve(app,decoded.request)
                    if(target==null)r.gate.malformed(address.id,address.nonce)
                    else r.gate.pending(address.id,address.nonce,target)
                }
                is Observation.Finished->r.gate.terminal(address.id,address.nonce,decoded.status)
                null->r.gate.malformed(address.id,address.nonce)
            }
        }}finally{synchronized(lock){signalTerminal(exact)}}
    }

    /** Only after the receiver has matched the active exact nonce. Fatal
     * and cancellation must poison before escaping with original identity. */
    internal fun captureExactCurrent(gate:OriginalInstallerCallbackGate,id:Int,nonce:String,operation:()->Unit) {
        try{operation()}catch(t:Throwable){
            gate.malformed(id,nonce)
            if(t is Error||t is CancellationException||t !is Exception)throw t
        }
    }

    private val resolverFlags=PackageManager.MATCH_SYSTEM_ONLY or PackageManager.MATCH_DEFAULT_ONLY or
        PackageManager.GET_RESOLVED_FILTER

    /**
     * Android14 ResolveInfo parcel omits isDefault. Keep the actual server
     * MATCH_DEFAULT_ONLY query and require the returned matched filter's
     * explicit default category and exact queried action. No visibility or
     * other positive system/permission identity substitute.
     */
    internal fun acceptsMatchedFilter(filter:IntentFilter?,action:String?):Boolean=
        filter!=null&&!action.isNullOrEmpty()&&
        filter.hasCategory(Intent.CATEGORY_DEFAULT)&&filter.hasAction(action)
    private fun system(info:ApplicationInfo):Boolean=
        info.enabled&&info.uid>0&&info.uid!=Process.myUid()&&
        info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)!=0&&
        UserHandle.getUserHandleForUid(info.uid)==Process.myUserHandle()
    private fun permission(app:Context,value:String?):Boolean=
        value==null||value.isEmpty()||app.checkSelfPermission(value)==PackageManager.PERMISSION_GRANTED
    private class Recipient(val component:ComponentName,val uid:Int,val user:UserHandle,val permission:String?)

    @Suppress("DEPRECATION")
    private fun exactActivity(app:Context,info:ActivityInfo):Recipient? {
        val pm=app.packageManager
        val pkg=info.packageName
        val name=info.name
        if(!packageName(pkg)||pkg==app.packageName||name.isNullOrEmpty()||name.length>512||
            !activityPattern.matches(name)||!info.enabled||!info.exported||!permission(app,info.permission))return null
        val application=info.applicationInfo?:return null
        if(application.packageName!=pkg||!system(application)||
            pm.checkPermission(Manifest.permission.INSTALL_PACKAGES,pkg)!=PackageManager.PERMISSION_GRANTED)return null
        val component=ComponentName(pkg,name)
        val again=pm.getActivityInfo(component,0)
        val current=pm.getApplicationInfo(pkg,0)
        val againApp=again.applicationInfo?:return null
        if(again.packageName!=pkg||again.name!=name||!again.enabled||!again.exported||
            again.permission!=info.permission||againApp.packageName!=pkg||againApp.uid!=application.uid||!system(againApp)||
            current.packageName!=pkg||current.uid!=application.uid||!system(current)||!permission(app,again.permission)||
            pm.checkPermission(Manifest.permission.INSTALL_PACKAGES,pkg)!=PackageManager.PERMISSION_GRANTED)return null
        return Recipient(component,application.uid,UserHandle.getUserHandleForUid(application.uid),info.permission)
    }
    @Suppress("DEPRECATION")
    private fun unique(app:Context,intent:Intent):Recipient? {
        val found=app.packageManager.queryIntentActivities(intent,resolverFlags)
        if(found.size!=1)return null
        val iterator=found.iterator()
        if(!iterator.hasNext())return null
        val only=iterator.next()
        if(iterator.hasNext()||found.size!=1||!acceptsMatchedFilter(only.filter,intent.action))return null
        return exactActivity(app,only.activityInfo?:return null)
    }

    /** Independently authoritative system/default confirmation and ordinary
     * install resolver must match exact package, UID and current user.
     * Inert content URI is only a query, never opened/granted/launched. */
    internal fun resolve(app:Context,request:PendingRequest):OriginalInstallerCallbackGate.PrivilegedAction? {
        try{
            if(!exactApp(app)||request.id<=0||request.action!=expectedAction(Build.VERSION.SDK_INT)||
                !packageName(request.recipientPackage)||request.recipientPackage==app.packageName)return null
            val candidate=unique(app,Intent(request.action))?:return null
            if(candidate.component.packageName!=request.recipientPackage)return null
            val ordinary=unique(app,Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(
                Uri.parse("content://cn.levanll.inventory.install-authority.invalid/base.apk"),
                "application/vnd.android.package-archive"))?:return null
            if(ordinary.component.packageName!=candidate.component.packageName||
                ordinary.uid!=candidate.uid||ordinary.user!=candidate.user)return null
            return OriginalInstallerCallbackGate.PrivilegedAction(request.action,candidate.component.packageName,
                candidate.component.className,candidate.uid,request.id,true,true,candidate.permission)
        }catch(e:CancellationException){throw e}catch(_:Exception){return null}
    }
}

class OriginalInstallerStatusReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        AndroidOriginalInstallerCallback.receive(context,intent)
    }
}
