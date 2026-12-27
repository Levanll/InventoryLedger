package cn.levanll.inventory.domain

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Fresh synthetic original debug package only. Native PackageInstaller
 * pre-commit primitive and exact product settle helper, not trusted
 * production signer admission, actual D5 stager or installation.
 */
class AndroidOriginalSessionSettleDeviceTest {
    private fun marker(value: String) {
        val b=Bundle()
        b.putString("original_session_settle",value)
        InstrumentationRegistry.getInstrumentation().sendStatus(2,b)
    }

    private fun fixture(): Context {
        val i=InstrumentationRegistry.getInstrumentation()
        val app=i.targetContext.applicationContext
        assertEquals("cn.levanll.inventory",app.packageName)
        assertEquals("cn.levanll.inventory.test",i.context.packageName)
        assertEquals(Process.myUid(),app.applicationInfo.uid)
        assertTrue(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        assertEquals(24,app.applicationInfo.minSdkVersion)
        assertEquals(34,app.applicationInfo.targetSdkVersion)
        assertEquals(34,Build.VERSION.SDK_INT)
        assertEquals("ranchu",Build.HARDWARE)
        assertEquals("sdk_gphone64_x86_64",Build.MODEL)
        assertEquals("google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys",
            Build.FINGERPRINT)
        assertEquals("synthetic-original-session-settle",InstrumentationRegistry.getArguments().getString("qaFixture"))
        assertTrue(app.databaseList().isEmpty())
        marker("IDENTITY_NO_DB")
        return app
    }

    private fun hash(file: File,expected:Long):String {
        val digest=MessageDigest.getInstance("SHA-256")
        val b=ByteArray(8192);var count=0L
        FileInputStream(file).use { input ->
            while(true) {
                val cap=minOf(b.size.toLong(),expected-count+1).toInt()
                val n=input.read(b,0,cap)
                if(n==-1)break
                assertTrue(n in 1..cap&&n.toLong()<=expected-count)
                count+=n;digest.update(b,0,n)
            }
        }
        assertEquals(expected,count)
        return digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }

    private fun exactInstalledApp(app:Context, bytes:Long, sha:String, signer:String) {
        val info=app.packageManager.getPackageInfo(app.packageName,AndroidOriginalArchiveInspector.signingFlags())
        val ai=info.applicationInfo?:error("missing installed application")
        assertEquals(app.packageName,info.packageName)
        assertEquals("1.4.4",info.versionName)
        assertEquals(10L,info.longVersionCode)
        assertEquals(Process.myUid(),ai.uid)
        assertTrue(ai.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        val signers=info.signingInfo?.apkContentsSigners?:error("missing installed signatures")
        assertEquals(1,signers.size)
        val actual=MessageDigest.getInstance("SHA-256").digest(signers.single().toByteArray())
            .joinToString(""){"%02x".format(it.toInt() and 255)}
        assertEquals(signer,actual)
        assertNotEquals(OriginalUpdateTrust.SIGNER,actual)
        assertEquals(app.applicationInfo.sourceDir,ai.sourceDir)
        val apk=File(ai.sourceDir)
        assertTrue(apk.isFile&&apk.length()==bytes)
        assertEquals(sha,hash(apk,bytes))
    }

    @Test fun actualNativeSessionBytesFsyncReadbackAbandonOnly() {
        val app=fixture()
        val args=InstrumentationRegistry.getArguments()
        val sha=args.getString("appSha256")?:error("missing APK pin")
        val bytes=args.getString("appBytes")?.toLongOrNull()?:error("missing APK size")
        assertTrue(bytes in 1L..OriginalUpdateTrust.MAX_APK_BYTES)
        assertTrue(sha.matches(Regex("[0-9a-f]{64}")))
        val signer=args.getString("debugSigner")?:error("missing APK signer")
        assertTrue(signer.matches(Regex("[0-9a-f]{64}")))
        exactInstalledApp(app,bytes,sha,signer)
        val apk=File(app.applicationInfo.sourceDir)
        assertTrue(apk.isFile&&apk.length()==bytes)
        assertEquals(sha,hash(apk,bytes))
        val beforeInstallPermission=app.packageManager.canRequestPackageInstalls()
        val installer=app.packageManager.packageInstaller
        // Read-only fixture baseline, no enumeration-based cleanup.
        assertTrue(installer.mySessions.isEmpty())
        val params=PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(app.packageName)
        params.setSize(bytes)
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        var handle:PackageInstaller.Session?=null
        var ownId:Int?=null
        var created:Long?=null
        var cleanupSafe=true
        var abandoned=false
        fun exactNames(session:PackageInstaller.Session, expected:Array<String>) {
            try { assertArrayEquals(expected,session.names) }
            catch(t:Throwable){cleanupSafe=false;throw t}
        }
        fun exact(id:Int, first:Boolean=false) {
            try {
                val info=installer.getSessionInfo(id)?:error("Session absent")
                assertEquals(id,info.sessionId)
                assertEquals(app.packageName,info.appPackageName)
                assertEquals(app.packageName,info.installerPackageName)
                assertEquals(Process.myUid(),info.installerUid)
                assertEquals(Process.myUserHandle(),info.user)
                assertEquals(PackageInstaller.SessionParams.MODE_FULL_INSTALL,info.mode)
                assertEquals(bytes,info.size)
                assertEquals(PackageInstaller.SessionParams.USER_ACTION_REQUIRED,info.requireUserAction)
                assertFalse(info.isCommitted)
                assertFalse(info.isSealed)
                assertFalse(info.isStaged)
                assertFalse(info.isMultiPackage)
                assertTrue(info.createdMillis>0L)
                if(first)created=info.createdMillis else assertEquals(created?:error("missing creation identity"),info.createdMillis)
            } catch(t:Throwable) {cleanupSafe=false;throw t}
        }
        try {
            val id=try { installer.createSession(params) } catch(t:Throwable) {cleanupSafe=false;throw t}
            assertTrue(id>0)
            ownId=id
            exact(id,true)
            val session=try { installer.openSession(id) } catch(t:Throwable) {cleanupSafe=false;throw t}
            handle=session
            exact(id)
            exactNames(session,emptyArray())
            val stream=try { session.openWrite("base.apk",0,bytes) } catch(t:Throwable){cleanupSafe=false;throw t}
            try {
                val buffer=ByteArray(8192);var count=0L
                FileInputStream(apk).use { input ->
                    while(true) {
                        val cap=minOf(buffer.size.toLong(),bytes-count+1).toInt()
                        val n=input.read(buffer,0,cap)
                        if(n==-1)break
                        assertTrue(n in 1..cap&&n.toLong()<=bytes-count)
                        stream.write(buffer,0,n);count+=n
                    }
                }
                assertEquals(bytes,count)
                session.fsync(stream)
            } finally {
                try {stream.close()}catch(t:Throwable){cleanupSafe=false;throw t}
            }
            exact(id)
            exactNames(session,arrayOf("base.apk"))
            val read=try{session.openRead("base.apk")}catch(t:Throwable){cleanupSafe=false;throw t}
            try {
                assertTrue(AndroidOriginalSessionStager.SessionBytes.matches(read,bytes,sha){})
            } finally {try{read.close()}catch(t:Throwable){cleanupSafe=false;throw t}}
            exact(id)
            exactNames(session,arrayOf("base.apk"))
            marker("SESSION_EXACT_FSYNC_READBACK")
        } finally {
            // One exact precommit abandon, then one known close. Unknown
            // handle/identity/stream closure never authorizes a guessed cleanup.
            val session=handle
            val id=ownId
            handle=null
            if(session!=null) {
                try {
                    if(cleanupSafe&&id!=null) {
                        exact(id)
                        session.abandon()
                        abandoned=true
                    }
                } catch(t:Throwable){cleanupSafe=false;throw t}
                finally {try{session.close()}catch(t:Throwable){cleanupSafe=false;throw t}}
            }
        }
        assertTrue(cleanupSafe&&abandoned)
        val id=ownId?:error("missing exact session")
        // Exercise the exact product SessionAbsence helper against the
        // actual owned native ID after one abandon/close. Still a debug
        // primitive, never trusted production D5 admission.
        val helper=AndroidOriginalSessionStager.SessionAbsence
        var first=true
        var observations=0
        var nulls=0
        val settled=helper.settle(observe={
            observations++
            val info=installer.getSessionInfo(id)
            if(first) {
                marker(if(info==null)"ABANDON_INITIAL_ABSENT" else "ABANDON_INITIAL_PRESENT")
                first=false
            }
            if(info==null){
                nulls++
                AndroidOriginalSessionStager.SessionAbsence.Observation.ABSENT
            } else helper.present(created!=null) {
                assertEquals(id,info.sessionId)
                assertEquals(app.packageName,info.appPackageName)
                assertEquals(app.packageName,info.installerPackageName)
                assertEquals(Process.myUid(),info.installerUid)
                assertEquals(created?:error("missing creation identity"),info.createdMillis)
                assertEquals(Process.myUserHandle(),info.user)
                assertEquals(PackageInstaller.SessionParams.MODE_FULL_INSTALL,info.mode)
                assertEquals(bytes,info.size)
                assertEquals(PackageInstaller.SessionParams.USER_ACTION_REQUIRED,info.requireUserAction)
                assertFalse(info.isMultiPackage)
                assertFalse(info.isStaged)
                assertFalse(info.isCommitted)
                true
            }
        },now=android.os.SystemClock::elapsedRealtime,pause=android.os.SystemClock::sleep)
        assertTrue("Active session absence unconfirmed",settled)
        assertEquals(2,nulls)
        assertTrue(observations in 2..101)
        marker("ABANDON_PRODUCT_HELPER_TWO_ABSENT")
        assertEquals(beforeInstallPermission,app.packageManager.canRequestPackageInstalls())
        assertTrue(app.databaseList().isEmpty())
        exactInstalledApp(app,bytes,sha,signer)
        marker("ABANDON_ONCE_ACTIVE_ABSENCE_NO_COMMIT")
    }

}
