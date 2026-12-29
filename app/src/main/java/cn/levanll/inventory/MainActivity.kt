package cn.levanll.inventory

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.ui.MainScreen
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.RestockShareGate
import cn.levanll.inventory.ui.RestockShareDialogRoute
import cn.levanll.inventory.ui.RestockSharePane
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.UpdateSettingsRouteGate
import cn.levanll.inventory.ui.RemovedSettingsRoutes
import cn.levanll.inventory.ui.RemovedSettingsPage
import cn.levanll.inventory.ui.theme.InventoryTheme

class MainActivity : ComponentActivity() {
    /** Exact instance capability, not a persisted or generic foreground assertion. */
    internal class UpdateForegroundLease internal constructor()
    private var updateForegroundLease:UpdateForegroundLease?=null
    private val updateSettingsRoutes=UpdateSettingsRouteGate()
    private val restockShares=RestockShareGate()
    private var restockShareForeground:Any?=null
    override fun onResume(){
        super.onResume()
        updateForegroundLease=UpdateForegroundLease()
        restockShareForeground=Any().also(restockShares::resume)
    }
    override fun onPause(){restockShareForeground=null;restockShares.pause();updateSettingsRoutes.invalidateRoot();updateForegroundLease=null;super.onPause()}
    override fun onStop(){restockShareForeground=null;restockShares.pause();updateSettingsRoutes.invalidateRoot();updateForegroundLease=null;super.onStop()}
    override fun onDestroy(){restockShareForeground=null;restockShares.destroy();updateSettingsRoutes.clearParent();updateForegroundLease=null;super.onDestroy()}
    internal fun currentUpdateForegroundLease():UpdateForegroundLease? =
        updateForegroundLease?.takeIf{ownsUpdateForegroundLease(it)}
    internal fun ownsUpdateForegroundLease(expected:UpdateForegroundLease):Boolean =
        Looper.myLooper()==Looper.getMainLooper()&&updateForegroundLease===expected&&
            lifecycle.currentState==Lifecycle.State.RESUMED&&!isFinishing&&!isDestroyed

    internal fun attachUpdateSettingsParent(parent:Any){
        if(currentUpdateForegroundLease()!=null)updateSettingsRoutes.attachParent(parent)
    }
    internal fun detachUpdateSettingsParent(parent:Any){
        if(Looper.myLooper()==Looper.getMainLooper())updateSettingsRoutes.detachParent(parent)
    }
    internal fun clearUpdateSettingsParent(){
        if(Looper.myLooper()==Looper.getMainLooper())updateSettingsRoutes.clearParent()
    }
    internal fun attachUpdateSettingsRoot(parent:Any,routes:RemovedSettingsRoutes,
        root:RemovedSettingsPage.Root):UpdateSettingsRouteGate.Lease? {
        val foreground=currentUpdateForegroundLease()?:return null
        return updateSettingsRoutes.attachRoot(parent,foreground,routes,root)
    }
    internal fun detachUpdateSettingsRoot(expected:UpdateSettingsRouteGate.Lease){
        if(Looper.myLooper()==Looper.getMainLooper())updateSettingsRoutes.detachRoot(expected)
    }
    internal fun ownsUpdateSettingsLease(expected:UpdateSettingsRouteGate.Lease):Boolean {
        val foreground=currentUpdateForegroundLease()?:return false
        return updateSettingsRoutes.current(expected,foreground)
    }

    private fun mainThread():Boolean = Looper.myLooper()==Looper.getMainLooper()
    private fun currentRestockShareForeground():Any? =
        restockShareForeground?.takeIf{mainThread()&&lifecycle.currentState==Lifecycle.State.RESUMED&&!isFinishing&&!isDestroyed}

    internal fun attachRestockShareParent(parent:Any) {
        if(mainThread()&&!isDestroyed)restockShares.attachParent(parent)
    }
    internal fun rotateRestockShareParent(old:Any,next:Any) {
        if(mainThread()&&!isDestroyed)restockShares.replaceParent(old,next)
    }
    internal fun detachRestockShareParent(parent:Any) {
        if(mainThread())restockShares.detachParent(parent)
    }
    internal fun attachRestockShareRoute(route:RestockShareDialogRoute) {
        if(mainThread()&&!isDestroyed)restockShares.attachRoute(route)
    }
    internal fun detachRestockShareRoute(route:RestockShareDialogRoute) {
        if(mainThread())restockShares.detachRoute(route)
    }
    internal fun prepareRestockShare(route:RestockShareDialogRoute,ticket:Any) {
        val foreground=currentRestockShareForeground()?:return
        restockShares.prepare(route,foreground,ticket)
    }
    internal fun requestRestockShare(route:RestockShareDialogRoute,preview:RestockSharePane.Preview) {
        val foreground=currentRestockShareForeground()?:return
        val attempt=restockShares.reserve(route,preview,foreground)?:return
        val current=currentRestockShareForeground()
        if(current!==foreground||!restockShares.consume(route,attempt,foreground)){
            route.cancelAttempt(attempt)
            return
        }
        var failed=false
        try {
            // No explicit recipient, URI, file, clipboard, callback or delivery assertion.
            if(currentRestockShareForeground()!==foreground||!restockShares.confirmsConsumed(route,attempt,foreground)){
                route.cancelAttempt(attempt);return
            }
            val chooser=createRestockShareChooser(attempt.text,attempt.language)
            if(currentRestockShareForeground()!==foreground||!restockShares.confirmsConsumed(route,attempt,foreground)){
                route.cancelAttempt(attempt);return
            }
            startActivity(chooser)
        } catch (_:RuntimeException) {
            failed=true
        } finally {
            restockShares.finish(route,attempt,foreground,failed)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 必须在 setContent 之前恢复语言，否则首帧会闪一下中文
        I18n.init(this)
        enableEdgeToEdge()
        setContent {
            InventoryTheme {
                val vm: MainViewModel = viewModel()
                MainScreen(vm = vm, updateActivity=this@MainActivity)
            }
        }
    }
}

/** Pure Android Intent construction; only the exact MainActivity gate may launch it. */
internal fun createRestockShareChooser(text:String,language:Lang):Intent {
    val send=Intent(Intent.ACTION_SEND).apply {
        type="text/plain"
        putExtra(Intent.EXTRA_TEXT,text)
    }
    val title=if(language==Lang.ZH)"分享补货核对清单" else "Share restock review"
    return Intent.createChooser(send,title)
}
