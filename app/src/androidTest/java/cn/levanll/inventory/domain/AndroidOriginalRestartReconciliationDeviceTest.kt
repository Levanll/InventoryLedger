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
 * Synthetic actual retained-startup inode replacement refusal only. No real Session, installation or production signer admission.
 */
class AndroidOriginalRestartReconciliationDeviceTest {
    private val target=OriginalInstallFence.Target("1.4.4",10L,"1.4.5",11L,12345L,"ab".repeat(32))
    private val reserved=OriginalInstallFence.Record(target,OriginalInstallFence.Phase.COMMIT_RESERVED,
        OriginalInstallFence.Session(42,123456L))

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
        assertEquals("synthetic-original-restart-reconciliation",InstrumentationRegistry.getArguments().getString("qaFixture"))
        assertTrue(app.databaseList().isEmpty())
        assertTrue(app.packageManager.packageInstaller.mySessions.isEmpty())
        marker("IDENTITY_NO_DB_NO_SESSION")
        val paths=frameworkPaths(app,true)
        assertNotEquals(paths.first,paths.second)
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
    private fun exactBytes(app:Context,record:OriginalInstallFence.Record,file:File) {
        val (root,canonicalRoot)=frameworkPaths(app,false)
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

    private fun missing(file:File):Boolean=try{Os.lstat(file.path);false}catch(e:android.system.ErrnoException){
        if(e.errno!=OsConstants.ENOENT)throw e
        true
    }

    private fun createOwn(app:Context,file:File) {
        val root=frameworkPaths(app,false).first
        assertEquals(root,file.parentFile)
        assertTrue(missing(file))
        val expected=OriginalInstallFence.encode(reserved)!!
        val fd=Os.open(file.path,OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or
            OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC or OsConstants.O_NONBLOCK,0x180)
        try {
            val before=Os.fstat(fd)
            assertTrue(OsConstants.S_ISREG(before.st_mode))
            assertEquals(Process.myUid(),before.st_uid)
            assertEquals(1L,before.st_nlink)
            assertEquals(0L,before.st_size)
            var offset=0
            while(offset<expected.size){
                val n=Os.write(fd,expected,offset,expected.size-offset)
                assertTrue(n in 1..expected.size-offset)
                offset+=n
            }
            Os.fsync(fd)
            val after=Os.fstat(fd)
            assertEquals(before.st_dev,after.st_dev);assertEquals(before.st_ino,after.st_ino)
            assertEquals(expected.size.toLong(),after.st_size)
            val named=Os.lstat(file.path)
            assertEquals(after.st_dev,named.st_dev);assertEquals(after.st_ino,named.st_ino)
        }finally{Os.close(fd)}
        exactBytes(app,reserved,file)
    }

    @Test fun equalBytesReplacementCannotRetireFirstObservedInode() {
        val app=fixture()
        val root=frameworkPaths(app,false).first
        val file=markerFile(app).absoluteFile
        val old=File(root,"qa-reconciliation-original-retained-marker")
        assertTrue(missing(file)&&missing(old))
        createOwn(app,file)
        val first=Os.lstat(file.path)
        val worker=OriginalInstallFence.WorkerAuthority()
        val native=AndroidOriginalInstallFence(app,worker)
        val observation=native.observeForStartup(worker) as? AndroidOriginalInstallFence.Observation.Present
            ?:error("Exact startup marker unavailable")
        assertEquals(reserved,observation.record)
        assertTrue(native.retainedStartupObservation(worker,observation))
        marker("FIRST_EXACT_STARTUP_ANCHOR_READ_PASS")
        // Only this disposable fixture owns both paths. Move the original
        // exact inode aside, then exclusively create equal bytes at marker.
        assertTrue(missing(old))
        val beforeMove=Os.lstat(file.path)
        assertEquals(first.st_dev,beforeMove.st_dev);assertEquals(first.st_ino,beforeMove.st_ino)
        Os.rename(file.path,old.path)
        assertTrue(missing(file))
        val moved=Os.lstat(old.path)
        assertEquals(first.st_dev,moved.st_dev);assertEquals(first.st_ino,moved.st_ino)
        exactBytes(app,reserved,old)
        createOwn(app,file)
        val replacement=Os.lstat(file.path)
        assertTrue(first.st_dev!=replacement.st_dev||first.st_ino!=replacement.st_ino)
        marker("EQUAL_BYTES_DISTINCT_INODE_REPLACEMENT")
        val job=kotlinx.coroutines.Job()
        assertEquals(AndroidOriginalInstallFence.RestartResult.ANCHOR_REFUSED,
            native.reconcileInstalledStartup(worker,observation,job))
        marker("ACTUAL_ANCHOR_REFUSED_BEFORE_INSTALLED_INSPECTION")
        assertFalse(native.retainedStartupObservation(worker,observation))
        assertEquals(AndroidOriginalInstallFence.RestartResult.HELD,
            native.reconcileInstalledStartup(worker,observation,job))
        assertFalse(native.releaseStartupObservation(worker,observation))
        job.cancel()
        exactBytes(app,reserved,file);exactBytes(app,reserved,old)
        val after=Os.lstat(file.path);val oldAfter=Os.lstat(old.path)
        assertEquals(replacement.st_dev,after.st_dev);assertEquals(replacement.st_ino,after.st_ino)
        assertEquals(first.st_dev,oldAfter.st_dev);assertEquals(first.st_ino,oldAfter.st_ino)
        assertTrue(app.databaseList().isEmpty())
        assertTrue(app.packageManager.packageInstaller.mySessions.isEmpty())
        marker("TERMINAL_BOTH_INODES_BYTES_UNCHANGED_NO_SESSION_NO_RETRY")
        // No fixture deletion. Both exact synthetic leaves disappear only
        // with the independently verified disposable emulator teardown.
    }
}
