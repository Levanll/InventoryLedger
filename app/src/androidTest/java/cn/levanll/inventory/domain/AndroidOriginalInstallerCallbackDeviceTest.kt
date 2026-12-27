package cn.levanll.inventory.domain

import android.Manifest
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.UserHandle
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * Fresh hosted isolated original debug APK only. Synthetic Intent parsing
 * and actual read-only system resolver, no broadcast/PendingIntent/Session,
 * commit/Activity/network/permission mutation/real data or install.
 */
class AndroidOriginalInstallerCallbackDeviceTest {
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val context=instrumentation.targetContext
    private val args=InstrumentationRegistry.getArguments()
    private val source get()=File(context.applicationInfo.sourceDir)
    private fun arg(key:String):String=args.getString(key) ?: error("Missing fixture argument")
    private fun expectedBytes():Long {
        val raw=arg("appBytes")
        require(raw.matches(Regex("[1-9][0-9]{0,8}")))
        return raw.toLong().also { require(it in 1L..64L*1024*1024) }
    }
    private fun shaArg(key:String):String=arg(key).also { require(it.matches(Regex("[0-9a-f]{64}"))) }
    private fun digest(input:InputStream,bytes:Long):String {
        require(bytes in 1L..64L*1024*1024)
        val hash=MessageDigest.getInstance("SHA-256")
        input.use {
            var count=0L
            val buffer=ByteArray(8192)
            while (true) {
                val limit=minOf(buffer.size.toLong(),bytes-count+1L).toInt()
                val n=it.read(buffer,0,limit)
                if(n == -1) break
                require(n in 1..limit && n.toLong()<=bytes-count)
                hash.update(buffer,0,n);count+=n
            }
            assertEquals(bytes,count)
        }
        return hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    private data class Identity(val packageName:String,val version:String,val code:Long,val uid:Int,
        val signer:String,val installPermission:Boolean?)

    @Suppress("DEPRECATION")
    private fun identity():Identity {
        val info=context.packageManager.getPackageInfo(context.packageName,
            AndroidOriginalArchiveInspector.signingFlags())
        val application=checkNotNull(info.applicationInfo)
        val signers=if(Build.VERSION.SDK_INT>=28) {
            val signing=checkNotNull(info.signingInfo)
            assertFalse(signing.hasMultipleSigners())
            signing.apkContentsSigners
        } else info.signatures
        val current=checkNotNull(signers)
        assertEquals(1,current.size)
        val cert=checkNotNull(current[0]).toByteArray()
        require(cert.size in 1..32768)
        val digest=MessageDigest.getInstance("SHA-256").digest(cert)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(shaArg("debugSigner"),digest)
        assertNotEquals("8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd",digest)
        val code=if(Build.VERSION.SDK_INT>=28) info.longVersionCode else info.versionCode.toLong()
        val allowed=if(Build.VERSION.SDK_INT>=26) context.packageManager.canRequestPackageInstalls() else null
        assertEquals("cn.levanll.inventory",info.packageName)
        assertEquals("1.4.4",info.versionName)
        assertEquals(10L,code)
        assertEquals(Process.myUid(),application.uid)
        assertTrue(application.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
        return Identity(info.packageName,checkNotNull(info.versionName),code,application.uid,digest,allowed)
    }

    private fun preflight():Identity {
        assertEquals("synthetic-original-installer-callback",arg("qaFixture"))
        val api=34
        assertEquals(api,Build.VERSION.SDK_INT)
        assertEquals("ranchu",Build.HARDWARE)
        val model=if(api==34) "sdk_gphone64_x86_64" else "Android SDK built for x86_64"
        val fingerprint=if(api==34)
            "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
            else "Android/sdk_google_phone_x86_64/generic_x86_64:7.0/NYC/6696031:userdebug/dev-keys"
        assertEquals(model,Build.MODEL)
        assertEquals(fingerprint,Build.FINGERPRINT)
        assertEquals("cn.levanll.inventory",context.packageName)
        assertEquals("cn.levanll.inventory.test",instrumentation.context.packageName)
        assertEquals(24,context.applicationInfo.minSdkVersion)
        assertEquals(34,context.applicationInfo.targetSdkVersion)
        assertTrue(context.databaseList().isEmpty())
        assertTrue(context.packageManager.packageInstaller.mySessions.isEmpty())
        assertEquals(expectedBytes(),source.length())
        assertEquals(shaArg("appSha256"),digest(FileInputStream(source),expectedBytes()))
        val before=identity()
        val receiver=ComponentName(context,OriginalInstallerStatusReceiver::class.java)
        @Suppress("DEPRECATION") val declared=context.packageManager.getReceiverInfo(receiver,0)
        assertEquals(receiver.packageName,declared.packageName)
        assertEquals(receiver.className,declared.name)
        assertEquals(Process.myUid(),declared.applicationInfo.uid)
        assertTrue(declared.enabled);assertFalse(declared.exported)
        @Suppress("DEPRECATION") val implicit=context.packageManager.queryBroadcastReceivers(
            Intent("cn.levanll.inventory.action.ORIGINAL_INSTALL_STATUS").setPackage(context.packageName),0)
        assertTrue(implicit.none{it.activityInfo?.name==receiver.className})
        marker("IDENTITY_PRIVATE_RECEIVER_NO_FILTER")
        return before
    }

    private fun terminal(before:Identity) {
        assertEquals(before,identity()) // including read-only install permission state
        assertTrue(context.databaseList().isEmpty())
        assertTrue(context.packageManager.packageInstaller.mySessions.isEmpty())
        assertEquals(expectedBytes(),source.length())
        assertEquals(shaArg("appSha256"),digest(FileInputStream(source),expectedBytes()))
        marker("TERMINAL_IDENTITY_PERMISSION_UNCHANGED")
    }

    private fun marker(value:String) {
        instrumentation.sendStatus(2,android.os.Bundle().apply { putString("original_install_callback",value) })
    }

    /** Direct synthetic parcelable value: parser must never dispatch its equals. */
    private class EqualsTrap:android.os.Parcelable {
        var calls=0
            private set
        override fun equals(other:Any?):Boolean {
            calls++
            throw AssertionError("synthetic arbitrary equals invoked")
        }
        override fun hashCode():Int=17
        override fun describeContents():Int=0
        override fun writeToParcel(dest:android.os.Parcel,flags:Int) {}
        companion object {
            @JvmField val CREATOR:android.os.Parcelable.Creator<EqualsTrap> =
                object:android.os.Parcelable.Creator<EqualsTrap> {
                    override fun createFromParcel(source:android.os.Parcel)=EqualsTrap()
                    override fun newArray(size:Int):Array<EqualsTrap?> = arrayOfNulls(size)
                }
        }
    }

    private val parser=AndroidOriginalInstallerCallback
    private val token="0123456789abcdef".repeat(4)
    private val sessionId=12345
    private val action="android.content.pm.action.CONFIRM_INSTALL"
    private val syntheticRecipient="cn.example.synthetic.installer"
    private fun address(tokenValue:String=token)=checkNotNull(
        AndroidOriginalInstallerCallback.Address.create(sessionId,tokenValue))
    private fun nested(pkg:String=syntheticRecipient,id:Int=sessionId,actionValue:String=action)=
        Intent(actionValue).setPackage(pkg).putExtra(PackageInstaller.EXTRA_SESSION_ID,id)
    private fun pending(a:AndroidOriginalInstallerCallback.Address=address(),inner:Intent=nested()):Intent =
        a.baseIntent().putExtra(PackageInstaller.EXTRA_SESSION_ID,sessionId)
            .putExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_PENDING_USER_ACTION)
            .putExtra(Intent.EXTRA_INTENT,inner)
    private fun terminalStatus(status:Int,a:AndroidOriginalInstallerCallback.Address=address()):Intent =
        a.baseIntent().putExtra(PackageInstaller.EXTRA_SESSION_ID,sessionId)
            .putExtra(PackageInstaller.EXTRA_STATUS,status)
            .putExtra(PackageInstaller.EXTRA_PACKAGE_NAME,context.packageName)
            .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE,"synthetic bounded status")
            .putExtra("android.content.pm.extra.LEGACY_STATUS",0)

    @Test fun exactPendingAddressAndNestedSchemaNoEffects() {
        val before=preflight()
        check(parser.expectedAction(24)=="android.content.pm.action.CONFIRM_PERMISSIONS")
        check(parser.expectedAction(28)=="android.content.pm.action.CONFIRM_PERMISSIONS")
        check(parser.expectedAction(29)==action&&parser.expectedAction(34)==action)
        check(parser.expectedAction(23)==null&&parser.expectedAction(35)==null)
        check(AndroidOriginalInstallerCallback.Address.create(0,token)==null)
        check(AndroidOriginalInstallerCallback.Address.create(sessionId,token.uppercase())==null)
        val a=address()
        val base=a.baseIntent()
        check(base.component==a.component&&base.action=="cn.levanll.inventory.action.ORIGINAL_INSTALL_STATUS"&&base.data==a.uri&&base.extras==null&&
            base.flags==0&&base.clipData==null&&base.`package`==null)
        val decoded=parser.decode(a,pending(a)) as? AndroidOriginalInstallerCallback.Observation.Pending
            ?:error("exact synthetic pending refused")
        check(decoded.request.action==action&&decoded.request.recipientPackage==syntheticRecipient&&
            decoded.request.id==sessionId)
        val preapproval="android.content.pm.extra.PRE_APPROVAL"
        check(parser.decode(a,pending(a).putExtra(preapproval,false)) is AndroidOriginalInstallerCallback.Observation.Pending)
        marker("EXACT_PENDING_SCHEMA_REDUCED")
        val invalid=listOf(
            pending(address("f".repeat(64))),
            pending(a).setAction("cn.example.wrong"),
            pending(a).setComponent(ComponentName(context.packageName,"cn.example.Wrong")),
            pending(a).setData(Uri.parse("inventory-original-install://wrong/fake")),
            pending(a).setPackage(context.packageName),
            pending(a).setType("text/plain"),
            pending(a).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            pending(a).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
            pending(a).addCategory(Intent.CATEGORY_DEFAULT),
            pending(a).apply{sourceBounds=android.graphics.Rect(0,0,1,1)},
            pending(a).putExtra(preapproval,true),
            pending(a).putExtra(preapproval,"false"),
            pending(a).apply { clipData=ClipData.newPlainText("synthetic","not forwarded") },
            pending(a).putExtra(PackageInstaller.EXTRA_SESSION_ID,sessionId.toLong()),
            pending(a).putExtra(PackageInstaller.EXTRA_SESSION_ID,sessionId+1),
            pending(a).putExtra(PackageInstaller.EXTRA_STATUS,"-1"),
            pending(a).putExtra("synthetic_unknown",true),
            pending(a).putExtra(Intent.EXTRA_INTENT,"wrong type"),
            pending(a,nested(pkg=context.packageName)),
            pending(a,nested(id=sessionId+1)),
            pending(a,nested().putExtra(PackageInstaller.EXTRA_SESSION_ID,sessionId.toLong())),
            pending(a,nested(actionValue="android.content.pm.action.CONFIRM_PERMISSIONS")),
            pending(a,nested().setComponent(ComponentName(syntheticRecipient,"cn.example.Wrong"))),
            pending(a,nested().setData(Uri.parse("content://cn.example.invalid/forbidden"))),
            pending(a,nested().setType("text/plain")),
            pending(a,nested().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)),
            pending(a,nested().addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)),
            pending(a,nested().addCategory(Intent.CATEGORY_DEFAULT)),
            pending(a,nested().apply{sourceBounds=android.graphics.Rect(0,0,1,1)}),
            pending(a,nested().putExtra(preapproval,false)),
            pending(a,nested().putExtra("synthetic_unknown","bad")),
            pending(a,nested().apply { clipData=ClipData.newPlainText("synthetic","not forwarded") }),
            pending(a,Intent(action).apply { selector=Intent("cn.example.selector") })
        )
        for((index,bad) in invalid.withIndex())assertNull("synthetic malformed index $index",parser.decode(a,bad))
        val trap=EqualsTrap()
        val trapNested=nested().putExtra(PackageInstaller.EXTRA_SESSION_ID,trap)
        @Suppress("DEPRECATION") val storedTrap=trapNested.extras?.get(PackageInstaller.EXTRA_SESSION_ID)
        assertSame(trap,storedTrap)
        assertNull(parser.decode(a,pending(a,trapNested)))
        assertEquals(0,trap.calls)
        val flagTrap=EqualsTrap()
        assertNull(parser.decode(a,pending(a).putExtra(preapproval,flagTrap)))
        assertEquals(0,flagTrap.calls)
        marker("EXACT_PENDING_MALFORMED_ALL_REFUSED")
        terminal(before)
    }

    @Test fun terminalKnownStatusesAndBoundedExtrasOnly() {
        val before=preflight();val a=address()
        val statuses=0..8
        for(status in statuses) {
            val result=parser.decode(a,terminalStatus(status,a)) as? AndroidOriginalInstallerCallback.Observation.Finished
            check(result?.status==status)
        }
        check((parser.decode(a,terminalStatus(PackageInstaller.STATUS_FAILURE_STORAGE,a)
            .putExtra(PackageInstaller.EXTRA_STORAGE_PATH,"/synthetic/not-accessed"))
            as? AndroidOriginalInstallerCallback.Observation.Finished)?.status==PackageInstaller.STATUS_FAILURE_STORAGE)
        check((parser.decode(a,terminalStatus(PackageInstaller.STATUS_FAILURE_CONFLICT,a)
            .putExtra(PackageInstaller.EXTRA_OTHER_PACKAGE_NAME,syntheticRecipient))
            as? AndroidOriginalInstallerCallback.Observation.Finished)?.status==PackageInstaller.STATUS_FAILURE_CONFLICT)
        val preapproval="android.content.pm.extra.PRE_APPROVAL"
        check((parser.decode(a,terminalStatus(0,a).putExtra(preapproval,false)) as? AndroidOriginalInstallerCallback.Observation.Finished)?.status==0)
        val invalid=listOf(
            terminalStatus(99,a),
            terminalStatus(0,a).putExtra(preapproval,true),
            terminalStatus(0,a).putExtra(preapproval,0),
            terminalStatus(PackageInstaller.STATUS_SUCCESS,a).apply { removeExtra(PackageInstaller.EXTRA_PACKAGE_NAME) },
            terminalStatus(PackageInstaller.STATUS_SUCCESS,a).putExtra(PackageInstaller.EXTRA_PACKAGE_NAME,"cn.example.bad"),
            terminalStatus(PackageInstaller.STATUS_SUCCESS,a).putExtra(PackageInstaller.EXTRA_PACKAGE_NAME,
                android.text.SpannableString(context.packageName) as CharSequence),
            terminalStatus(PackageInstaller.STATUS_SUCCESS,a).putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE,"x".repeat(2049)),
            terminalStatus(PackageInstaller.STATUS_SUCCESS,a).putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE,123),
            terminalStatus(PackageInstaller.STATUS_SUCCESS,a).putExtra("android.content.pm.extra.LEGACY_STATUS","0"),
            terminalStatus(PackageInstaller.STATUS_SUCCESS,a).putExtra(PackageInstaller.EXTRA_OTHER_PACKAGE_NAME,syntheticRecipient),
            terminalStatus(PackageInstaller.STATUS_SUCCESS,a).putExtra(PackageInstaller.EXTRA_STORAGE_PATH,"/synthetic"),
            terminalStatus(PackageInstaller.STATUS_FAILURE_STORAGE,a).putExtra(PackageInstaller.EXTRA_STORAGE_PATH,"x".repeat(1025)),
            terminalStatus(PackageInstaller.STATUS_FAILURE,a).putExtra(Intent.EXTRA_INTENT,nested()),
            terminalStatus(PackageInstaller.STATUS_FAILURE,a).putExtra("synthetic_unknown","bad")
        )
        for((index,bad) in invalid.withIndex())assertNull("synthetic terminal index $index",parser.decode(a,bad))
        val charSequence=terminalStatus(PackageInstaller.STATUS_SUCCESS,a).putExtra(
            PackageInstaller.EXTRA_PACKAGE_NAME,android.text.SpannableString(context.packageName) as CharSequence)
        @Suppress("DEPRECATION") val storedText=charSequence.extras?.get(PackageInstaller.EXTRA_PACKAGE_NAME)
        check(storedText is CharSequence&&storedText !is String)
        assertNull(parser.decode(a,charSequence))
        val trap=EqualsTrap()
        val trapFinal=terminalStatus(PackageInstaller.STATUS_SUCCESS,a).putExtra(PackageInstaller.EXTRA_PACKAGE_NAME,trap)
        @Suppress("DEPRECATION") val storedTrap=trapFinal.extras?.get(PackageInstaller.EXTRA_PACKAGE_NAME)
        assertSame(trap,storedTrap)
        assertNull(parser.decode(a,trapFinal))
        assertEquals(0,trap.calls)
        marker("TERMINAL_KNOWN_ENUMS_AND_MALFORMED_REFUSAL")
        terminal(before)
    }

    @Suppress("DEPRECATION")
    @Test fun actualUniqueSystemRecipientAndFreshTypedTargetNeverLaunched() {
        val before=preflight()
        val pm=context.packageManager
        val defaultAction=IntentFilter(action).apply{addCategory(Intent.CATEGORY_DEFAULT)}
        val missingDefault=IntentFilter(action)
        val wrongAction=IntentFilter("cn.example.synthetic.WRONG").apply{addCategory(Intent.CATEGORY_DEFAULT)}
        assertTrue(parser.acceptsMatchedFilter(defaultAction,action))
        assertFalse(parser.acceptsMatchedFilter(null,action))
        assertFalse(parser.acceptsMatchedFilter(missingDefault,action))
        assertFalse(parser.acceptsMatchedFilter(wrongAction,action))
        assertFalse(parser.acceptsMatchedFilter(defaultAction,null))
        marker("MATCHED_FILTER_NEGATIVES_REFUSED")
        val flags=PackageManager.MATCH_SYSTEM_ONLY or PackageManager.MATCH_DEFAULT_ONLY or
            PackageManager.GET_RESOLVED_FILTER
        val found=pm.queryIntentActivities(Intent(action),flags)
        check(found.size==1)
        val matched=checkNotNull(found[0].filter)
        check(matched.hasCategory(Intent.CATEGORY_DEFAULT)&&matched.hasAction(action))
        val info=checkNotNull(found[0].activityInfo)
        val app=checkNotNull(info.applicationInfo)
        val component=ComponentName(info.packageName,info.name)
        check(info.enabled&&info.exported&&app.enabled&&app.uid>0&&app.uid!=Process.myUid()&&
            app.packageName==info.packageName&&app.flags and
                (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)!=0)
        check(UserHandle.getUserHandleForUid(app.uid)==Process.myUserHandle())
        check(pm.checkPermission(Manifest.permission.INSTALL_PACKAGES,info.packageName)==PackageManager.PERMISSION_GRANTED)
        val ordinary=pm.queryIntentActivities(Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(
            Uri.parse("content://cn.levanll.inventory.install-authority.invalid/base.apk"),
            "application/vnd.android.package-archive"),flags)
        check(ordinary.size==1&&ordinary[0].activityInfo?.packageName==info.packageName)
        val ordinaryMatched=checkNotNull(ordinary[0].filter)
        check(ordinaryMatched.hasCategory(Intent.CATEGORY_DEFAULT)&&ordinaryMatched.hasAction(Intent.ACTION_INSTALL_PACKAGE))
        val ordinaryInfo=checkNotNull(ordinary[0].activityInfo)
        val ordinaryApp=checkNotNull(ordinaryInfo.applicationInfo)
        check(ordinaryApp.uid==app.uid&&ordinaryApp.packageName==info.packageName&&ordinaryInfo.enabled&&ordinaryInfo.exported&&
            ordinaryApp.enabled&&ordinaryApp.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)!=0&&
            UserHandle.getUserHandleForUid(ordinaryApp.uid)==Process.myUserHandle()&&
            pm.checkPermission(Manifest.permission.INSTALL_PACKAGES,ordinaryInfo.packageName)==PackageManager.PERMISSION_GRANTED)
        val a=address()
        val parsed=parser.decode(a,pending(a,nested(pkg=info.packageName))) as? AndroidOriginalInstallerCallback.Observation.Pending
            ?:error("known actual system recipient schema refused")
        val recipient=checkNotNull(parser.resolve(context,parsed.request))
        check(recipient.action==action&&recipient.packageName==component.packageName&&
            recipient.activityName==component.className&&recipient.uid==app.uid&&recipient.sessionId==sessionId&&
            recipient.systemOnly&&recipient.installPermission&&recipient.activityPermission==info.permission)
        marker("ACTUAL_UNIQUE_PRIVILEGED_SYSTEM_RECIPIENT_EXACT")
        check(parser.resolve(context,parsed.request)==recipient)
        check(parser.resolve(context,AndroidOriginalInstallerCallback.PendingRequest(action,syntheticRecipient,sessionId))==null)
        check(parser.resolve(context,AndroidOriginalInstallerCallback.PendingRequest("cn.example.wrong",info.packageName,sessionId))==null)
        check(parser.resolve(context,AndroidOriginalInstallerCallback.PendingRequest(action,info.packageName,0))==null)
        // No startActivity, PendingIntent, actual installer callback or session.
        marker("FRESH_TYPED_RECIPIENT_RECHECKED_NO_LAUNCH")
        terminal(before)
    }
}
