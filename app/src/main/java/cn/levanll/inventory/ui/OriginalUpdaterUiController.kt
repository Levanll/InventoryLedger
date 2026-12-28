package cn.levanll.inventory.ui

import cn.levanll.inventory.MainActivity
import cn.levanll.inventory.domain.AndroidOriginalUpdateRuntime
import cn.levanll.inventory.domain.OriginalUpdateCheckPolicy
import cn.levanll.inventory.domain.OriginalUpdateOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One UI projection of the existing process owner; no new transport, prefs writer or installer. */
internal data class OriginalUpdateUiState(
    val loaded:Boolean=false,
    val channelReady:Boolean=false,
    val observed:AndroidOriginalUpdateRuntime.Bound.UiObservation?=null,
    val busy:Boolean=false,
    val message:Message?=null
) {
    enum class Message { NOT_CONFIRMED, PERMISSION_SETTINGS_OPENED, REOPEN_AFTER_VERIFICATION, RECONCILIATION_HELD }
    val state:OriginalUpdateOwner.State get()=observed?.state?:OriginalUpdateOwner.State.Idle
    val consent:OriginalUpdateCheckPolicy.Consent? get()=observed?.consent?.consent
    val validConsent:Boolean get()=observed?.consent?.validLast==true&&consent!=null&&consent!=OriginalUpdateCheckPolicy.Consent.INVALID
    val canEnable:Boolean get()=loaded&&!busy&&channelReady&&validConsent&&observed?.trusted==true&&observed?.admission?.canEnableConsent==true
    val canDisable:Boolean get()=loaded&&validConsent&&observed?.trusted==true&&
        (consent!=OriginalUpdateCheckPolicy.Consent.DENIED||busy)
    val canManual:Boolean get()=loaded&&!busy&&channelReady&&validConsent&&observed?.trusted==true&&consent==OriginalUpdateCheckPolicy.Consent.ALLOWED&&observed?.admission?.canStart==true&&observed?.proxyDirect==true
    val candidate:OriginalUpdateOwner.CandidateReceipt? get()=(state as? OriginalUpdateOwner.State.Verified)?.receipt
    val pending:OriginalUpdateOwner.PendingPresentation? get()=
        observed?.pending?.takeIf{(state as? OriginalUpdateOwner.State.CommitReserved)?.selection===it.selection}
}

internal class OriginalUpdaterUiController(private val scope:CoroutineScope,
    private val runtime:AndroidOriginalUpdateRuntime.Bound) {
    private val _state=MutableStateFlow(OriginalUpdateUiState())
    val state=_state.asStateFlow()
    private var started=false
    private var channelReady=false
    private var latestRead:Any=Any()
    private var command:Any?=null

    fun start(){
        if(started||!scope.isActive)return
        started=true
        scope.launch {
            channelReady=try{runtime.productionAvailable()}
                catch(e:CancellationException){currentCoroutineContext().ensureActive();false}catch(_:Exception){false}
            refresh()
            // Only the owner's legacy typed ALLOWED and 24h durable reservation
            // can issue automatic traffic. Never write a default preference.
            if(command==null&&_state.value.canManual&&_state.value.state===OriginalUpdateOwner.State.Idle){
                try{runtime.startProduction(OriginalUpdateCheckPolicy.Trigger.AUTO)}
                catch(e:CancellationException){currentCoroutineContext().ensureActive()}catch(_:Exception){}
                refresh()
            }
            while(isActive){
                delay(if(_state.value.state is OriginalUpdateOwner.State.Checking||
                    _state.value.state is OriginalUpdateOwner.State.Downloading||
                    _state.value.state is OriginalUpdateOwner.State.CommitReserved)500L else 1500L)
                refresh()
            }
        }
    }

    private suspend fun refresh(){
        val token=Any();latestRead=token
        val observed=try{runtime.observeUi()}
            catch(e:CancellationException){currentCoroutineContext().ensureActive();null}catch(_:Exception){null}
        if(!scope.isActive||latestRead!==token)return
        _state.value=_state.value.copy(loaded=true,channelReady=channelReady,observed=observed,busy=command!=null)
    }

    private fun run(expected:OriginalUpdateUiState,replace:Boolean=false,work:suspend ()->OriginalUpdateUiState.Message?){
        if(!scope.isActive||_state.value!==expected||command!=null&&!replace)return
        val token=Any();command=token;latestRead=Any()
        _state.value=expected.copy(busy=true,message=null)
        scope.launch {
            var message:OriginalUpdateUiState.Message?=null
            try{message=work()}
            catch(e:CancellationException){message=OriginalUpdateUiState.Message.NOT_CONFIRMED;throw e}
            catch(_:Exception){message=OriginalUpdateUiState.Message.NOT_CONFIRMED}
            finally{
                if(command===token){
                    command=null
                    latestRead=Any()
                    if(scope.isActive)_state.value=_state.value.copy(busy=false,message=message)
                }
            }
            refresh()
        }
    }
    private fun result(ok:Boolean)=if(ok)null else OriginalUpdateUiState.Message.NOT_CONFIRMED

    fun setConsent(expected:OriginalUpdateUiState,enabled:Boolean){
        if(if(enabled)!expected.canEnable else !expected.canDisable)return
        run(expected,replace=!enabled){
            val saved=runtime.changeConsent(enabled)==OriginalUpdateOwner.ConsentResult.SAVED
            if(saved&&enabled&&runtime.observeUi().proxyDirect==true)runtime.startProduction(OriginalUpdateCheckPolicy.Trigger.AUTO)
            result(saved)
        }
    }
    fun manual(expected:OriginalUpdateUiState){
        if(!expected.canManual)return
        run(expected){result(runtime.startProduction(OriginalUpdateCheckPolicy.Trigger.MANUAL))}
    }
    fun dismiss(expected:OriginalUpdateUiState){
        val candidate=expected.candidate?:return
        run(expected){result(runtime.dismissVerified(candidate))}
    }
    fun download(expected:OriginalUpdateUiState){
        val candidate=expected.candidate?:return
        run(expected){result(runtime.download(candidate))}
    }
    fun cancel(expected:OriginalUpdateUiState){
        when(val current=expected.state){
            is OriginalUpdateOwner.State.Checking->run(expected){result(runtime.cancelCheck(current.ticket))}
            is OriginalUpdateOwner.State.Downloading->run(expected){result(runtime.cancelDownload(current.selection))}
            is OriginalUpdateOwner.State.Downloaded->run(expected){result(runtime.cancelDownload(current.selection))}
            is OriginalUpdateOwner.State.PreparingInstall->run(expected){result(runtime.cancelDownload(current.selection))}
            is OriginalUpdateOwner.State.InstallReady->run(expected){result(runtime.cancelDownload(current.selection))}
            is OriginalUpdateOwner.State.ConfirmingInstall->run(expected){result(runtime.cancelDownload(current.selection))}
            else->Unit
        }
    }
    fun prepare(expected:OriginalUpdateUiState){
        val current=expected.state as? OriginalUpdateOwner.State.Downloaded?:return
        if(expected.observed?.permissionAllowed!=true)return
        run(expected){result(runtime.requestPrepareInstall(current.selection))}
    }
    fun confirm(expected:OriginalUpdateUiState){
        val current=expected.state as? OriginalUpdateOwner.State.InstallReady?:return
        run(expected){result(runtime.requestConfirmInstall(current.selection))}
    }
    fun openPermission(expected:OriginalUpdateUiState,activity:MainActivity,lease:UpdateSettingsRouteGate.Lease){
        val current=expected.state as? OriginalUpdateOwner.State.Downloaded?:return
        if(expected.observed?.permissionAllowed!=false||!activity.ownsUpdateSettingsLease(lease))return
        run(expected){
            if(runtime.openInstallPermission(current.selection,activity,lease))OriginalUpdateUiState.Message.PERMISSION_SETTINGS_OPENED
            else OriginalUpdateUiState.Message.NOT_CONFIRMED
        }
    }
    fun continueInstall(expected:OriginalUpdateUiState,activity:MainActivity,lease:UpdateSettingsRouteGate.Lease){
        val pending=expected.pending?:return
        if(!activity.ownsUpdateSettingsLease(lease))return
        run(expected){result(runtime.continuePending(pending,activity,lease))}
    }
    fun reconcile(expected:OriginalUpdateUiState){
        if(expected.observed?.restartPending!=true)return
        run(expected){
            if(runtime.reconcileStartupInstalled())OriginalUpdateUiState.Message.REOPEN_AFTER_VERIFICATION
            else OriginalUpdateUiState.Message.RECONCILIATION_HELD
        }
    }
}
