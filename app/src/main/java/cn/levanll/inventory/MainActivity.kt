package cn.levanll.inventory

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
import cn.levanll.inventory.ui.UpdateSettingsRouteGate
import cn.levanll.inventory.ui.RemovedSettingsRoutes
import cn.levanll.inventory.ui.RemovedSettingsPage
import cn.levanll.inventory.ui.theme.InventoryTheme

class MainActivity : ComponentActivity() {
    /** Exact instance capability, not a persisted or generic foreground assertion. */
    internal class UpdateForegroundLease internal constructor()
    private var updateForegroundLease:UpdateForegroundLease?=null
    private val updateSettingsRoutes=UpdateSettingsRouteGate()
    override fun onResume(){
        super.onResume()
        updateForegroundLease=UpdateForegroundLease()
    }
    override fun onPause(){updateSettingsRoutes.invalidateRoot();updateForegroundLease=null;super.onPause()}
    override fun onStop(){updateSettingsRoutes.invalidateRoot();updateForegroundLease=null;super.onStop()}
    override fun onDestroy(){updateSettingsRoutes.clearParent();updateForegroundLease=null;super.onDestroy()}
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
