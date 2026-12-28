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
import cn.levanll.inventory.ui.theme.InventoryTheme

class MainActivity : ComponentActivity() {
    /** Exact instance capability, not a persisted or generic foreground assertion. */
    internal class UpdateForegroundLease internal constructor()
    private var updateForegroundLease:UpdateForegroundLease?=null
    override fun onResume(){
        super.onResume()
        updateForegroundLease=UpdateForegroundLease()
    }
    override fun onPause(){updateForegroundLease=null;super.onPause()}
    override fun onStop(){updateForegroundLease=null;super.onStop()}
    override fun onDestroy(){updateForegroundLease=null;super.onDestroy()}
    internal fun currentUpdateForegroundLease():UpdateForegroundLease? =
        updateForegroundLease?.takeIf{ownsUpdateForegroundLease(it)}
    internal fun ownsUpdateForegroundLease(expected:UpdateForegroundLease):Boolean =
        Looper.myLooper()==Looper.getMainLooper()&&updateForegroundLease===expected&&
            lifecycle.currentState==Lifecycle.State.RESUMED&&!isFinishing&&!isDestroyed

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 必须在 setContent 之前恢复语言，否则首帧会闪一下中文
        I18n.init(this)
        enableEdgeToEdge()
        setContent {
            InventoryTheme {
                val vm: MainViewModel = viewModel()
                MainScreen(vm = vm)
            }
        }
    }
}
