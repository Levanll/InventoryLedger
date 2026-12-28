package cn.levanll.inventory.domain

import kotlinx.coroutines.Job

/**
 * Inactive process-only installer callback state. A typed callback is supplied
 * only by the eventual trusted Android adapter after exact nonce/session and
 * actual privileged system activity validation. No PendingIntent, Activity
 * launch, install success assertion, durable reconciliation or OS call here.
 * Exact actor registers it only under the original owner lock; these small
 * pure observations also serialize with owner detach. Actual UI admission
 * still requires that owner and fresh native system target verification.
 */
internal class OriginalInstallerCallbackGate(private val sessionId:Int,private val nonce:String,private val sdk:Int) {
    init { require(sessionId>0&&nonce.length==64&&nonce.matches(Regex("[0-9a-f]{64}"))&&sdk in 24..34) }

    data class PrivilegedAction(val action:String,val packageName:String,val activityName:String,
        val uid:Int,val sessionId:Int,val systemOnly:Boolean,val installPermission:Boolean,
        val activityPermission:String?=null)
    enum class Terminal { SUCCESS_REPORTED, FAILED_REPORTED }
    sealed interface State {
        data object Reserved:State
        data object InFlight:State
        data object DrainedAwaitingStatus:State
        data class Pending(val exact:PendingAction):State
        data object PendingLaunched:State
        data class Reported(val terminal:Terminal):State
        data object Hold:State
        data object Detached:State
    }
    class PendingAction internal constructor(internal val identity:PrivilegedAction)
    private var state:State=State.Reserved
    private var pending:PendingAction?=null
    private var terminal:Terminal?=null
    private var terminalStatus:Int?=null
    private var commitStarted=false
    private var retiredBeforeCall=false
    private var nativeClaim:NativeClaim?=null
    private var observedPending=false
    private var launched=false
    private var poisoned=false

    companion object {
        /** Final caller identity is the actual admitted Job, never a substitute. */
        internal fun sameActiveJob(admitted:Job,current:Job?):Boolean=admitted===current&&admitted.isActive
    }

    @Synchronized fun state():State=state
    @Synchronized fun beginCommit():Boolean=beginOwned()
    /** Actual registry claim only, after exact owner check and sender
     * retrieval. Read actual Job at this synchronized linearization. */
    internal class NativeClaim internal constructor()
    @Synchronized internal fun beginCommitForActiveJob(job:Job):NativeClaim? {
        if(!job.isActive)return null
        val claim=NativeClaim()
        if(!job.isActive||!beginOwned())return null
        nativeClaim=claim
        return claim
    }
    /** Exact independently issued token once, never a matching-field assertion. */
    @Synchronized internal fun consumeNativeClaim(expected:NativeClaim):Boolean {
        if(nativeClaim!==expected||poisoned)return false
        // No actual Binder call has happened yet; an unexpected matching
        // status before sender release cannot authorize a real call.
        if(terminal!=null||observedPending){poison();return false}
        nativeClaim=null
        return true
    }
    private fun beginOwned():Boolean {
        if(state!==State.Reserved||commitStarted||retiredBeforeCall)return false
        commitStarted=true
        state=State.InFlight
        return true
    }
    /** Atomic with beginCommit; detach alone does not prove no attempted call. */
    @Synchronized fun retireReservedNoCall():Boolean {
        if(commitStarted||retiredBeforeCall||
            state!==State.Reserved&&state!==State.Detached)return false
        retiredBeforeCall=true
        pending=null;terminal=null;terminalStatus=null;state=State.Detached
        return true
    }
    private fun exact(id:Int,token:String):Boolean=id==sessionId&&token==nonce
    private fun actionExpected()=if(sdk<=28)"android.content.pm.action.CONFIRM_PERMISSIONS"
        else "android.content.pm.action.CONFIRM_INSTALL"
    private fun valid(identity:PrivilegedAction):Boolean =
        identity.action==actionExpected()&&identity.sessionId==sessionId&&
        identity.packageName.length in 1..255&&identity.packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))&&
        identity.activityName.length in 1..512&&
        identity.activityName.matches(Regex("""[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)+"""))&&
        identity.uid>0&&identity.systemOnly&&identity.installPermission&&
        (identity.activityPermission==null||identity.activityPermission.length<=512)

    private fun poison(){
        poisoned=true;pending=null;terminal=null;terminalStatus=null
        if(state!==State.InFlight)state=State.Hold
    }

    /**
     * Static nonexported receiver later checks actual callback envelope and
     * reconstructs no arbitrary Intent. Synchronous status during commit is
     * only recorded; no UI/cleanup publication before physical drain.
     */
    @Synchronized fun pending(id:Int,token:String,identity:PrivilegedAction):Boolean {
        if(!exact(id,token)||poisoned||
            state!==State.InFlight&&state!==State.DrainedAwaitingStatus&&state !is State.Pending)return false
        if(terminal!=null){if(state===State.InFlight)poison();return false}
        if(!valid(identity)){poison();return false}
        if(observedPending){if(pending?.identity!=identity)poison();return false}
        observedPending=true
        val exact=PendingAction(identity)
        pending=exact
        if(state===State.DrainedAwaitingStatus)state=State.Pending(exact)
        return true
    }

    @Synchronized fun terminal(id:Int,token:String,status:Int):Boolean {
        if(!exact(id,token)||poisoned||state===State.Reserved||state===State.Hold||
            state===State.Detached||state is State.Reported)return false
        if(terminal!=null){
            if(state===State.InFlight&&terminalStatus!=status)poison()
            return false
        }
        val report=when(status){
            0->Terminal.SUCCESS_REPORTED
            in 1..7->Terminal.FAILED_REPORTED
            8->if(sdk==34)Terminal.FAILED_REPORTED else {poison();return false}
            else->{poison();return false}
        }
        terminal=report;terminalStatus=status
        pending=null
        if(state!==State.InFlight)state=State.Reported(report)
        return true
    }

    /** Only the trusted exact native envelope adapter may report malformed current content. */
    @Synchronized fun malformed(id:Int,token:String):Boolean {
        if(!exact(id,token)||poisoned||
            state===State.Detached||state===State.Hold||state is State.Reported)return false
        poison()
        return true
    }

    /** Actual call and exact handle cleanup must be known before publication. */
    @Synchronized fun commitReturned(accepted:Boolean,drained:Boolean):Boolean {
        if(state!==State.InFlight)return false
        if(!accepted||!drained||poisoned){
            pending=null;terminal=null;terminalStatus=null;state=State.Hold
            return false
        }
        state=terminal?.let{State.Reported(it)}?:pending?.let{State.Pending(it)}?:State.DrainedAwaitingStatus
        return true
    }

    /**
     * One exact explicit foreground action after fresh actual PM identity
     * recheck. Returned identity is typed target metadata, not a raw Intent.
     * The actual UI boundary reconstructs only action/component/session ID.
     */
    @Synchronized fun consumePending(expected:PendingAction,fresh:PrivilegedAction,explicitForeground:Boolean):PrivilegedAction? {
        val current=state as? State.Pending?:return null
        if(current.exact!==expected||pending!==expected||launched||!explicitForeground)return null
        if(!valid(fresh)||fresh!=expected.identity){poison();return null}
        pending=null;launched=true;state=State.PendingLaunched
        return fresh
    }

    /** Actual native claim reads both Jobs at the same synchronized admission. */
    @Synchronized internal fun consumePendingForActiveJobs(expected:PendingAction,fresh:PrivilegedAction,
        physical:Job,caller:Job):PrivilegedAction? {
        if(!physical.isActive||!caller.isActive)return null
        return consumePending(expected,fresh,true)
    }

    /** Revoke does not infer cancellation of an already attempted OS call. */
    @Synchronized fun detach(){
        pending=null;terminal=null;terminalStatus=null;state=State.Detached
    }
}
