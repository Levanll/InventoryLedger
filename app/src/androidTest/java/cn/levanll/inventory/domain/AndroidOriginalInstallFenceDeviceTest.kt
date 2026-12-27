package cn.levanll.inventory.domain

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * Synthetic durable marker only, no PackageInstaller session or real source
 * file, no actual installation or production signer admission.
 */
class AndroidOriginalInstallFenceDeviceTest {
    private val target=OriginalInstallFence.Target("1.4.4",10L,"1.4.5",11L,12345L,"ab".repeat(32))
    private val session=OriginalInstallFence.Session(42,123456L)
    private val creating=OriginalInstallFence.Record(target,OriginalInstallFence.Phase.CREATING)
    private val created=OriginalInstallFence.Record(target,OriginalInstallFence.Phase.CREATED,session)
    private val retired=OriginalInstallFence.Record(target,OriginalInstallFence.Phase.SOURCE_RETIRED,session)
    private val reserved=OriginalInstallFence.Record(target,OriginalInstallFence.Phase.COMMIT_RESERVED,session)

    private fun marker(value:String){
        val b=Bundle();b.putString("original_install_fence",value)
        InstrumentationRegistry.getInstrumentation().sendStatus(2,b)
    }
    private fun fixture():Context {
        val i=InstrumentationRegistry.getInstrumentation()
        val app=i.targetContext.applicationContext
        assertEquals("cn.levanll.inventory",app.packageName)
        assertEquals("cn.levanll.inventory.test",i.context.packageName)
        assertEquals(Process.myUid(),app.applicationInfo.uid)
        assertTrue(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0)
        assertEquals(24,app.applicationInfo.minSdkVersion)
        assertEquals(34,app.applicationInfo.targetSdkVersion)
        val packageInfo=app.packageManager.getPackageInfo(app.packageName,0)
        assertEquals("1.4.4",packageInfo.versionName)
        assertEquals(10L,packageInfo.longVersionCode)
        assertEquals(34,Build.VERSION.SDK_INT)
        assertEquals("ranchu",Build.HARDWARE)
        assertEquals("sdk_gphone64_x86_64",Build.MODEL)
        assertEquals("google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys",
            Build.FINGERPRINT)
        assertEquals("synthetic-original-install-fence",InstrumentationRegistry.getArguments().getString("qaFixture"))
        assertTrue(app.databaseList().isEmpty())
        assertTrue(app.packageManager.packageInstaller.mySessions.isEmpty())
        marker("IDENTITY_NO_DB_NO_SESSION")
        val paths=frameworkPaths(app,true)
        if(paths.first==paths.second){marker("ROOT_LEXICAL_DIRECT");error("Alias qualification not observed")}
        marker("ROOT_VERIFIED_ANCESTOR_ALIAS")
        return app
    }

    /** Independent exact framework direct-child and native alias identity. */
    private fun frameworkPaths(app:Context,admission:Boolean):Pair<File,File> {
        fun hold():Nothing {
            if(admission)marker("ROOT_FRAMEWORK_IDENTITY_HOLD")
            error("Framework marker directory identity refused")
        }
        if(app.isDeviceProtectedStorage)hold()
        val parent=app.dataDir.absoluteFile
        val infoParent=File(app.applicationInfo.dataDir?:hold()).absoluteFile
        val root=app.noBackupFilesDir.absoluteFile
        if(parent!=infoParent||parent.name!=app.packageName||root!=File(parent,"no_backup")||
            !AndroidOriginalInstallFence.FrameworkPathShape.lexical(parent,infoParent,root))hold()
        val ps=Os.lstat(parent.path);val rs=Os.lstat(root.path)
        fun ownedDir(x:android.system.StructStat)=OsConstants.S_ISDIR(x.st_mode)&&x.st_uid==Process.myUid()
        if(!ownedDir(ps)||!ownedDir(rs))hold()
        val canonicalParent=parent.canonicalFile
        val canonicalRoot=root.canonicalFile
        if(canonicalParent.name!=app.packageName||canonicalRoot!=File(canonicalParent,"no_backup")||
            !AndroidOriginalInstallFence.FrameworkPathShape.canonical(canonicalParent,canonicalRoot))hold()
        val cps=Os.lstat(canonicalParent.path);val crs=Os.lstat(canonicalRoot.path)
        if(!ownedDir(cps)||!ownedDir(crs)||ps.st_dev!=cps.st_dev||ps.st_ino!=cps.st_ino||
            rs.st_dev!=crs.st_dev||rs.st_ino!=crs.st_ino)hold()
        val pa=Os.lstat(parent.path);val ra=Os.lstat(root.path)
        if(!ownedDir(pa)||!ownedDir(ra)||pa.st_dev!=ps.st_dev||pa.st_ino!=ps.st_ino||
            ra.st_dev!=rs.st_dev||ra.st_ino!=rs.st_ino)hold()
        return root to canonicalRoot
    }

    private fun markerFile(app:Context)=File(app.noBackupFilesDir,"inventory-original-install.marker-v1")
    private fun exactBytes(app:Context,record:OriginalInstallFence.Record) {
        val (root,canonicalRoot)=frameworkPaths(app,false)
        val file=markerFile(app).absoluteFile
        assertEquals(root,file.parentFile)
        val expected=OriginalInstallFence.encode(record)!!
        val before=Os.lstat(file.path)
        assertTrue(OsConstants.S_ISREG(before.st_mode))
        assertEquals(Process.myUid(),before.st_uid)
        assertEquals(1L,before.st_nlink)
        assertEquals(0x180,before.st_mode and 0x1ff)
        assertEquals(expected.size.toLong(),before.st_size)
        val canonicalFile=file.canonicalFile
        assertEquals(File(canonicalRoot,file.name),canonicalFile)
        val canonicalBefore=Os.lstat(canonicalFile.path)
        assertEquals(before.st_dev,canonicalBefore.st_dev);assertEquals(before.st_ino,canonicalBefore.st_ino)
        assertEquals(before.st_mode,canonicalBefore.st_mode);assertEquals(before.st_uid,canonicalBefore.st_uid)
        assertEquals(before.st_size,canonicalBefore.st_size);assertEquals(before.st_nlink,canonicalBefore.st_nlink)
        // Independent bounded actual read of our own synthetic exact marker.
        val buf=ByteArray(expected.size+1);var count=0
        val fd=Os.open(file.path,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
            OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC,0)
        try{
            val pinned=Os.fstat(fd)
            assertEquals(before.st_dev,pinned.st_dev);assertEquals(before.st_ino,pinned.st_ino)
            assertEquals(before.st_size,pinned.st_size);assertEquals(before.st_uid,pinned.st_uid)
            assertEquals(before.st_mode,pinned.st_mode);assertEquals(before.st_nlink,pinned.st_nlink)
            while(count<buf.size){
                val n=Os.read(fd,buf,count,buf.size-count)
                if(n==0)break
                assertTrue(n in 1..(buf.size-count));count+=n
            }
        }finally{Os.close(fd)}
        assertEquals(expected.size,count)
        assertArrayEquals(expected,buf.copyOf(count))
        val after=Os.lstat(file.path)
        assertEquals(before.st_dev,after.st_dev);assertEquals(before.st_ino,after.st_ino)
        assertEquals(before.st_size,after.st_size);assertEquals(before.st_mode,after.st_mode)
        assertEquals(before.st_uid,after.st_uid);assertEquals(before.st_nlink,after.st_nlink)
        assertEquals(canonicalFile,file.canonicalFile)
        val canonicalAfter=Os.lstat(canonicalFile.path)
        assertEquals(before.st_dev,canonicalAfter.st_dev);assertEquals(before.st_ino,canonicalAfter.st_ino)
        assertEquals(before.st_mode,canonicalAfter.st_mode);assertEquals(before.st_uid,canonicalAfter.st_uid)
        assertEquals(before.st_size,canonicalAfter.st_size);assertEquals(before.st_nlink,canonicalAfter.st_nlink)
    }

    private fun source():OriginalPrivateFileStage.Receipt {
        val candidate=OriginalUpdateTrust.Candidate(
            OriginalUpdateTrust.Descriptor(target.version,target.code.toInt(),"12".repeat(20),
                "InventoryLedger-${target.version}.apk",target.bytes,target.sha256),
            "https://github.com/Levanll/InventoryLedger/releases/download/v${target.version}/InventoryLedger-${target.version}.apk")
        val completion=OriginalUpdateCheckSession.Completion.Verified(candidate)
        val owner=OriginalInstallSession()
        val choice=owner.select(completion,completion,mapOf(OriginalUpdateCheckPolicy.ENABLED to true,
            OriginalUpdateCheckPolicy.LAST_CHECK to 100L))!!
        // Typed synthetic receipt only. No fake production key or actual file.
        return OriginalPrivateFileStage.Receipt(choice,Any(),target.bytes,target.sha256)
    }

    @Test fun actualDurableMarkerAppendAndExactOwnerClose() {
        val app=fixture()
        marker("PID=${Process.myPid()}")
        val worker=OriginalInstallFence.WorkerAuthority()
        val foreign=OriginalInstallFence.WorkerAuthority()
        val native=AndroidOriginalInstallFence(app,worker)
        assertEquals(AndroidOriginalInstallFence.Observation.Unknown,native.observe(foreign))
        assertNull(native.begin(foreign,creating))
        assertEquals(AndroidOriginalInstallFence.Observation.Absent,native.observe(worker))
        assertFalse(markerFile(app).exists())
        val lease=native.begin(worker,creating)?:error("Durable marker unavailable")
        var closed=false
        try{
            assertSame(creating,lease.currentRecord(worker))
            exactBytes(app,creating)
            assertEquals(AndroidOriginalInstallFence.Observation.Present(creating),native.observe(worker))
            marker("CREATING_EXACT")
            assertNull(lease.currentRecord(foreign))
            assertTrue(lease.cleanupUnconfirmed(foreign))
            assertNull(lease.markCreated(foreign,created))
            assertFalse(lease.close(foreign))
            exactBytes(app,creating)
            assertFalse(lease.cleanupUnconfirmed(worker))
            val c=lease.markCreated(worker,created)?:error("Created append unavailable")
            assertEquals(created,c.record);exactBytes(app,created)
            assertEquals(AndroidOriginalInstallFence.Observation.Present(created),native.observe(worker))
            marker("SYNTHETIC_CREATED_EXACT_FOREIGN_REFUSED")
            val source=source()
            assertNull(lease.markSourceRetired(foreign,c,source,retired))
            exactBytes(app,created)
            val r=lease.markSourceRetired(worker,c,source,retired)?:error("Retired append unavailable")
            assertEquals(retired,r.record);exactBytes(app,retired)
            assertEquals(AndroidOriginalInstallFence.Observation.Present(retired),native.observe(worker))
            marker("SYNTHETIC_SOURCE_RETIRED_EXACT")
            assertNull(lease.reserveCommit(foreign,r,reserved))
            exactBytes(app,retired)
            val q=lease.reserveCommit(worker,r,reserved)?:error("Reservation unavailable")
            assertEquals(reserved,q.record);exactBytes(app,reserved)
            assertEquals(AndroidOriginalInstallFence.Observation.Present(reserved),native.observe(worker))
            marker("SYNTHETIC_COMMIT_RESERVED_EXACT")
            closed=true
            assertTrue(lease.close(worker))
            assertFalse(lease.cleanupUnconfirmed(worker))
            assertNull(lease.currentRecord(worker))
            assertFalse(lease.close(worker))
            assertNull(native.begin(worker,creating))
            exactBytes(app,reserved)
            assertEquals(AndroidOriginalInstallFence.Observation.Present(reserved),native.observe(worker))
            assertTrue(app.databaseList().isEmpty())
            assertTrue(app.packageManager.packageInstaller.mySessions.isEmpty())
            marker("EXACT_CLOSE_MARKER_RETAINED_NO_SESSION")
        } finally {if(!closed)lease.close(worker)}
        // Deliberately no marker deletion. Disposable AVD teardown only.
    }

    @Test fun actualNewInvocationObservesDurableReservedMarkerWithoutMutation() {
        val app=fixture()
        val rawPid=InstrumentationRegistry.getArguments().getString("firstPid")
            ?:error("Missing first synthetic PID")
        assertTrue(rawPid.matches(Regex("[1-9][0-9]{0,9}")))
        val old=rawPid.toIntOrNull()?:error("Invalid first synthetic PID")
        assertTrue(old>0&&Process.myPid()!=old)
        marker("PID=${Process.myPid()}")
        val worker=OriginalInstallFence.WorkerAuthority()
        val native=AndroidOriginalInstallFence(app,worker)
        exactBytes(app,reserved)
        assertEquals(AndroidOriginalInstallFence.Observation.Present(reserved),native.observe(worker))
        // Deliberate synthetic attempt against the existing exact record:
        // never creates/replaces it, admitted preexisting refusal latches.
        assertNull(native.begin(worker,creating))
        assertEquals(AndroidOriginalInstallFence.Observation.Unknown,native.observe(worker))
        assertNull(native.begin(worker,creating))
        exactBytes(app,reserved)
        // Read-only observation is not authorization to clear or recover.
        assertTrue(app.databaseList().isEmpty())
        assertTrue(app.packageManager.packageInstaller.mySessions.isEmpty())
        marker("NEW_INVOCATION_PRESENT_BEGIN_REFUSED_STICKY_NO_SESSION")
    }
}
