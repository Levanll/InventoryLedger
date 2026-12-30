package cn.levanll.inventory.domain

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import java.util.concurrent.CancellationException

/** Actual official system settings recipient, no settings mutation or launch here. */
internal object AndroidOriginalPermissionSettings {
    internal data class Recipient(val component:ComponentName,val uid:Int,val user:UserHandle,val permission:String?)
    private val packagePattern=Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    private val activityPattern=Regex("""[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_$]*)+""")
    private fun system(a:ApplicationInfo):Boolean =
        a.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)!=0
    private fun permission(app:Context,value:String?):Boolean =
        value==null||(value.length in 1..512&&app.packageManager.checkPermission(value,app.packageName)==PackageManager.PERMISSION_GRANTED)

    private fun exact(app:Context,info:ActivityInfo):Recipient? {
        val p=info.packageName;val n=info.name;val a=info.applicationInfo?:return null
        if(!info.exported||!info.enabled||!a.enabled||p.length !in 3..255||!p.matches(packagePattern)||
            n.length !in 1..512||!n.matches(activityPattern)||p!=a.packageName||p==app.packageName||
            a.uid<=0||a.uid==Process.myUid()||!system(a)||!permission(app,info.permission)||
            UserHandle.getUserHandleForUid(a.uid)!=Process.myUserHandle())return null
        return Recipient(ComponentName(p,n),a.uid,UserHandle.getUserHandleForUid(a.uid),info.permission)
    }
    internal fun acceptsFilter(filter:IntentFilter?,action:String,packageData:Boolean):Boolean =
        filter!=null&&filter.hasAction(action)&&filter.hasCategory(Intent.CATEGORY_DEFAULT)&&
            filter.countDataTypes()==0&&
            (if(packageData)filter.countDataSchemes()==1&&filter.getDataScheme(0)=="package"
             else filter.countDataSchemes()==0)

    @Suppress("DEPRECATION")
    private fun unique(app:Context,intent:Intent,packageData:Boolean):Recipient? {
        val pm=app.packageManager
        val flags=PackageManager.MATCH_SYSTEM_ONLY or PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER
        val found=pm.queryIntentActivities(intent,flags)
        if(found.size!=1)return null
        val result=found[0]
        if(!acceptsFilter(result.filter,intent.action?:return null,packageData))return null
        val target=exact(app,result.activityInfo?:return null)?:return null
        val fresh=pm.getActivityInfo(target.component,0)
        if(exact(app,fresh)!=target)return null
        val application=pm.getApplicationInfo(target.component.packageName,0)
        if(!application.enabled||!system(application)||application.packageName!=target.component.packageName||
            application.uid!=target.uid||UserHandle.getUserHandleForUid(application.uid)!=target.user)return null
        return target
    }

    internal fun resolve(context:Context):Recipient? {
        return try {
        val app=context.applicationContext
        if(Build.VERSION.SDK_INT<26||app.packageName!=OriginalUpdateTrust.PACKAGE||
            app.applicationInfo.uid!=Process.myUid())return null
        val target=unique(app,Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.fromParts("package",OriginalUpdateTrust.PACKAGE,null)),true)?:return null
        val ordinary=unique(app,Intent(Settings.ACTION_SETTINGS),false)?:return null
        target.takeIf{it.component.packageName==ordinary.component.packageName&&it.uid==ordinary.uid&&it.user==ordinary.user}
    }catch(e:CancellationException){throw e}
        catch(_:Exception){null}
    }
}
