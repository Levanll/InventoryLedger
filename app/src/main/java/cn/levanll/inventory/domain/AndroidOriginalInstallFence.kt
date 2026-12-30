package cn.levanll.inventory.domain

import android.content.Context
import android.os.Build
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * Inactive exact noBackup marker. Not a second update owner. Trusted
 * same-process sole writer; no hostile same-UID atomicity claim. A known
 * durable CREATING record precedes any Session allocation. Later appends
 * never truncate or replace it. Any uncertainty blocks new work/restart.
 */
internal class AndroidOriginalInstallFence(context:Context,authority:OriginalInstallFence.WorkerAuthority) {
    private val access=OriginalInstallFence.WorkerAccess(authority)
    private val admittedObservation=OriginalInstallFence.ObservationLatch()
    private val app=context.applicationContext
    private val uid=Process.myUid()
    private val cloexec=if(Build.VERSION.SDK_INT>=27)OsConstants.O_CLOEXEC else 0
    private val readFlags=OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or cloexec
    private val writeFlags=OsConstants.O_RDWR or OsConstants.O_APPEND or OsConstants.O_NOFOLLOW or
        OsConstants.O_NONBLOCK or cloexec
    private val markerName="inventory-original-install.marker-v1"
    private var attempted=false
    private var firstObservation:Observation?=null
    private var retainedStartup:StartupAnchor?=null

    sealed interface Observation {
        data object Absent:Observation
        data class Present(val record:OriginalInstallFence.Record):Observation
        data object Unknown:Observation
    }
    private data class Node(val dev:Long,val ino:Long)
    private fun node(x:StructStat)=Node(x.st_dev,x.st_ino)
    private fun demand(ok:Boolean){if(!ok)throw IOException("Install marker unavailable")}
    private fun dir(x:StructStat)=OsConstants.S_ISDIR(x.st_mode)&&x.st_uid==uid
    private fun regular(x:StructStat)=OsConstants.S_ISREG(x.st_mode)&&x.st_uid==uid&&
        x.st_nlink==1L&&(x.st_mode and 0x1ff)==0x180&&x.st_size in 0L..OriginalInstallFence.MAX_BYTES.toLong()
    private fun rank(t:Throwable)=when(t){is Error->3;is CancellationException->2;else->1}
    private fun higher(a:Throwable?,b:Throwable):Throwable=if(a==null||rank(b)>rank(a))b else a

    private data class Root(val file:File,val fd:FileDescriptor,val identity:Node,
        val parent:File,val parentFd:FileDescriptor,val parentIdentity:Node,
        val canonicalFile:File,val canonicalParent:File)
    private data class StartupAnchor(val observed:Observation.Present,val root:Root,
        val marker:FileDescriptor,val identity:Node,val bytes:ByteArray)
    /** Pure shape only. Native lexical/canonical inode checks are separate. */
    internal object FrameworkPathShape {
        private fun clean(file:File)=file.isAbsolute&&file.path.split(File.separatorChar).none{it=="."||it==".."}
        fun lexical(parent:File,infoParent:File,leaf:File):Boolean =
            clean(parent)&&clean(infoParent)&&clean(leaf)&&parent==infoParent&&
                parent.name==OriginalUpdateTrust.PACKAGE&&leaf==File(parent,"no_backup")
        fun canonical(parent:File,leaf:File):Boolean =
            clean(parent)&&clean(leaf)&&parent.name==OriginalUpdateTrust.PACKAGE&&
                leaf==File(parent,"no_backup")
    }

    private fun root():Root {
        demand(app.packageName==OriginalUpdateTrust.PACKAGE&&app.applicationInfo.uid==uid&&
            !app.isDeviceProtectedStorage)
        val parent=app.dataDir.absoluteFile
        val infoParent=File(app.applicationInfo.dataDir?:throw IOException("Install marker unavailable")).absoluteFile
        val file=app.noBackupFilesDir.absoluteFile
        // Exact framework data directory and direct child, never caller path.
        demand(FrameworkPathShape.lexical(parent,infoParent,file))
        // Lexical final components must be actual owned directories BEFORE
        // canonical resolution. A verified Android ancestor alias is allowed
        // only when both canonical final components match the exact nodes.
        val parentBefore=Os.lstat(parent.path)
        val before=Os.lstat(file.path)
        demand(dir(parentBefore)&&dir(before))
        val canonicalParent=parent.canonicalFile
        val canonicalFile=file.canonicalFile
        demand(FrameworkPathShape.canonical(canonicalParent,canonicalFile))
        val canonicalParentBefore=Os.lstat(canonicalParent.path)
        val canonicalBefore=Os.lstat(canonicalFile.path)
        demand(dir(canonicalParentBefore)&&dir(canonicalBefore)&&
            node(canonicalParentBefore)==node(parentBefore)&&node(canonicalBefore)==node(before))
        // O_DIRECTORY is not a public SDK constant. Existing-path opens
        // are read-only/nonblocking/nofollow, then exact fstat directories.
        val parentFd=Os.open(parent.path,readFlags,0)
        var rootFd:FileDescriptor?=null
        try {
            val parentPinned=Os.fstat(parentFd)
            val parentAfterOpen=Os.lstat(parent.path)
            demand(dir(parentPinned)&&dir(parentAfterOpen)&&node(parentBefore)==node(parentPinned)&&
                node(parentAfterOpen)==node(parentPinned))
            val fd=Os.open(file.path,readFlags,0)
            rootFd=fd
            val pinned=Os.fstat(fd)
            demand(dir(pinned)&&node(before)==node(pinned))
            val result=Root(file,fd,node(pinned),parent,parentFd,node(parentPinned),canonicalFile,canonicalParent)
            exact(result)
            return result
        } catch(t:Throwable) {
            var terminal=t
            try{rootFd?.let{Os.close(it)}}catch(close:Throwable){terminal=higher(terminal,close)}
            try{Os.close(parentFd)}catch(close:Throwable){terminal=higher(terminal,close)}
            throw terminal
        }
    }
    private fun exact(root:Root) {
        fun same(file:File,expected:Node):Boolean {
            val stat=Os.lstat(file.path)
            return dir(stat)&&node(stat)==expected
        }
        // No canonical resolution before checking lexical final types.
        demand(same(root.parent,root.parentIdentity)&&same(root.file,root.identity))
        demand(root.parent.canonicalFile==root.canonicalParent&&root.file.canonicalFile==root.canonicalFile)
        val parentFd=Os.fstat(root.parentFd);val fd=Os.fstat(root.fd)
        demand(dir(parentFd)&&node(parentFd)==root.parentIdentity&&dir(fd)&&node(fd)==root.identity&&
            same(root.canonicalParent,root.parentIdentity)&&same(root.canonicalFile,root.identity)&&
            same(root.parent,root.parentIdentity)&&same(root.file,root.identity))
    }
    private fun path(root:Root)=File(root.file,markerName)
    private fun absent(root:Root):Boolean {
        exact(root)
        val missing=try{Os.lstat(path(root).path);false}catch(e:ErrnoException){
            if(e.errno!=OsConstants.ENOENT)throw e
            true
        }
        exact(root)
        return missing
    }
    private fun exactFile(root:Root,fd:FileDescriptor,identity:Node):StructStat {
        exact(root)
        val a=Os.fstat(fd);val b=Os.lstat(path(root).path)
        demand(regular(a)&&regular(b)&&node(a)==identity&&node(b)==identity&&a.st_size==b.st_size)
        exact(root)
        return a
    }
    private fun read(root:Root,fd:FileDescriptor,identity:Node):ByteArray {
        val before=exactFile(root,fd,identity)
        demand(Os.lseek(fd,0L,OsConstants.SEEK_SET)==0L)
        val buffer=ByteArray(OriginalInstallFence.MAX_BYTES+1)
        var count=0
        while(count<buffer.size){
            val n=Os.read(fd,buffer,count,buffer.size-count)
            demand(n in 0..buffer.size-count)
            if(n==0)break
            count+=n
        }
        val after=exactFile(root,fd,identity)
        demand(count<=OriginalInstallFence.MAX_BYTES&&count.toLong()==before.st_size&&after.st_size==before.st_size)
        return buffer.copyOf(count)
    }
    private fun write(root:Root,fd:FileDescriptor,anchor:FileDescriptor,identity:Node,suffix:ByteArray,whole:ByteArray) {
        demand(exactFile(root,fd,identity).st_size==exactFile(root,anchor,identity).st_size)
        var count=0
        while(count<suffix.size){
            val n=Os.write(fd,suffix,count,suffix.size-count)
            demand(n in 1..suffix.size-count);count+=n
        }
        Os.fsync(fd)
        demand(read(root,anchor,identity).contentEquals(whole))
        exactFile(root,fd,identity)
        // Directory durability is required even for a newly created name.
        Os.fsync(root.fd)
        demand(read(root,anchor,identity).contentEquals(whole))
        exactFile(root,fd,identity)
    }

    /** Independent exact detached RO bytes; no pathname substitution. */
    private fun readDetached(root:Root,fd:FileDescriptor,identity:Node,expected:ByteArray):Boolean {
        fun exactDetached():Boolean {
            exact(root)
            val stat=Os.fstat(fd)
            return node(stat)==identity&&stat.st_nlink==0L&&OsConstants.S_ISREG(stat.st_mode)&&
                stat.st_uid==uid&&(stat.st_mode and 0x1ff)==0x180&&stat.st_size==expected.size.toLong()&&absent(root)
        }
        if(!exactDetached())return false
        if(Os.lseek(fd,0L,OsConstants.SEEK_SET)!=0L)return false
        val buf=ByteArray(expected.size+1);var count=0
        while(count<buf.size){
            val n=Os.read(fd,buf,count,buf.size-count)
            if(n !in 0..(buf.size-count))return false
            if(n==0)break
            count+=n
        }
        return count==expected.size&&buf.copyOf(count).contentEquals(expected)&&exactDetached()
    }

    /** Ordinary observation never retains descriptors. */
    fun observe(expected:OriginalInstallFence.WorkerAuthority):Observation =
        access.run<Observation>(expected,Observation.Unknown){
            if(retainedStartup!=null)return@run Observation.Unknown
            admittedObservation.observe<Observation>(Observation.Unknown,{it===Observation.Unknown}){observeOwned(false)}
                .also{if(firstObservation==null)firstObservation=it}
        }

    /**
     * Only the production startup binding requests retention. A complete
     * first Present is pinned read-only until its single explicit reconcile
     * or exact descriptor-only release; no later equal-byte inode substitute.
     */
    internal fun observeForStartup(expected:OriginalInstallFence.WorkerAuthority):Observation =
        access.run<Observation>(expected,Observation.Unknown){
            if(firstObservation!=null||attempted||retainedStartup!=null)return@run Observation.Unknown
            admittedObservation.observe<Observation>(Observation.Unknown,{it===Observation.Unknown}){observeOwned(true)}
                .also{firstObservation=it}
        }

    private fun observeOwned(retain:Boolean):Observation {
        var r:Root?=null
        var fd:FileDescriptor?=null
        var error:Throwable?=null
        var result:Observation=Observation.Unknown
        try {
            val opened=root();r=opened
            if(absent(opened)) result=Observation.Absent
            else {
                val before=Os.lstat(path(opened).path)
                demand(regular(before)&&before.st_size>0L)
                val f=Os.open(path(opened).path,readFlags,0);fd=f
                val identity=node(before)
                val bytes=read(opened,f,identity)
                val parsed=OriginalInstallFence.decode(bytes)
                if(parsed!=null){
                    val present=Observation.Present(parsed)
                    result=present
                    if(retain&&parsed.phase==OriginalInstallFence.Phase.COMMIT_RESERVED){
                        // Transfer owned descriptors only after exact read.
                        retainedStartup=StartupAnchor(present,opened,f,identity,bytes)
                        fd=null;r=null
                    }
                }
            }
        }catch(t:Throwable){error=t}
        finally {
            try{fd?.let{Os.close(it)}}catch(t:Throwable){error=higher(error,t)}
            try{r?.let{Os.close(it.fd)}}catch(t:Throwable){error=higher(error,t)}
            try{r?.let{Os.close(it.parentFd)}}catch(t:Throwable){error=higher(error,t)}
        }
        val t=error
        if(t is Error||t is CancellationException)throw t
        return if(t==null)result else Observation.Unknown
    }

    /** Actual read-only check of this exact first-observation anchor, not authority to remove. */
    internal fun retainedStartupObservation(expected:OriginalInstallFence.WorkerAuthority,
        observation:Observation.Present):Boolean=access.run(expected,false){
            val retained=retainedStartup?:return@run false
            if(attempted||admittedObservation.held||firstObservation!==observation||retained.observed!==observation)
                return@run false
            try {
                demand(read(retained.root,retained.marker,retained.identity).contentEquals(retained.bytes))
                true
            }catch(t:Throwable){
                retainedStartup=null
                attempted=true
                admittedObservation.hold()
                var terminal=t
                try{closeRetained(retained)}catch(other:Throwable){terminal=higher(terminal,other)}
                if(terminal is Error||terminal is CancellationException)throw terminal
                false
            }
        }

    /** Descriptor-only terminal release; no unlink, no retry of any close. */
    internal fun releaseStartupObservation(expected:OriginalInstallFence.WorkerAuthority,
        observation:Observation.Present):Boolean=access.run(expected,false){
            val retained=retainedStartup?:return@run false
            if(retained.observed!==observation)return@run false
            retainedStartup=null
            attempted=true
            admittedObservation.hold()
            closeRetained(retained)
        }

    private fun closeRetained(retained:StartupAnchor):Boolean {
        var terminal:Throwable?=null
        try{Os.close(retained.marker)}catch(t:Throwable){terminal=t}
        try{Os.close(retained.root.fd)}catch(t:Throwable){terminal=higher(terminal,t)}
        try{Os.close(retained.root.parentFd)}catch(t:Throwable){terminal=higher(terminal,t)}
        val t=terminal
        if(t is Error||t is CancellationException)throw t
        return t==null
    }

    /**
     * Exact first admitted Present observation; no same-adapter create,
     * no caller-supplied witness/predicate/path. Refusal after admission
     * is sticky and not retried by this process binding.
     */
    internal enum class RestartResult { RETIRED, ANCHOR_REFUSED, HELD }
    internal fun reconcileInstalledStartup(expected:OriginalInstallFence.WorkerAuthority,
        observation:Observation.Present,job:kotlinx.coroutines.Job):RestartResult =
        access.run(expected,RestartResult.HELD){
            val retained=retainedStartup?:return@run RestartResult.HELD
            if(retained.observed!==observation)return@run RestartResult.HELD
            if(attempted||admittedObservation.held||firstObservation!==observation||
                observation.record.phase!=OriginalInstallFence.Phase.COMMIT_RESERVED){
                retainedStartup=null
                admittedObservation.hold()
                closeRetained(retained)
                return@run RestartResult.HELD
            }
            // Detach exact known reference before any physical effect; no
            // second call can read, remove or close these descriptors.
            retainedStartup=null
            attempted=true
            val result=try{reconcileOwned(retained,job)}catch(t:Throwable){
                admittedObservation.hold();throw t
            }
            if(result!=RestartResult.RETIRED)admittedObservation.hold()
            result
        }

    private fun installedIdentity(record:OriginalInstallFence.Record):OriginalInstallTrust.Identity {
        val identity=AndroidOriginalArchiveInspector.observeInstalled(app)
            ?:throw IOException("Install reconciliation unavailable")
        demand(OriginalInstallFence.restartTargetMatches(record,identity))
        demand(app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE==0)
        return identity
    }

    @Suppress("DEPRECATION")
    private fun installedBase():File {
        val info=app.packageManager.getApplicationInfo(OriginalUpdateTrust.PACKAGE,0)
        demand(info.packageName==OriginalUpdateTrust.PACKAGE&&info.uid==uid&&info.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE==0&&
            info.splitSourceDirs.isNullOrEmpty()&&app.applicationInfo.splitSourceDirs.isNullOrEmpty())
        val path=info.sourceDir?:throw IOException("Install reconciliation unavailable")
        val file=File(path)
        demand(file.isAbsolute&&file.name=="base.apk"&&
            file.path.split(File.separatorChar).none{it=="."||it==".."}&&
            app.applicationInfo.sourceDir==path&&info.publicSourceDir==path&&
            app.applicationInfo.publicSourceDir==path)
        return file
    }

    private fun installedExact(file:File,fd:FileDescriptor,identity:Node,bytes:Long):StructStat {
        val x=Os.fstat(fd);val y=Os.lstat(file.path)
        // Installed APK is system-owned, not required to be app-owned.
        demand(OsConstants.S_ISREG(x.st_mode)&&OsConstants.S_ISREG(y.st_mode)&&
            node(x)==identity&&node(y)==identity&&x.st_size==bytes&&y.st_size==bytes&&
            x.st_nlink>=1L&&y.st_nlink==x.st_nlink&&x.st_uid==y.st_uid&&
            x.st_mtime==y.st_mtime&&x.st_ctime==y.st_ctime)
        return x
    }

    private fun installedHash(file:File,fd:FileDescriptor,identity:Node,
        target:OriginalInstallFence.Target,job:kotlinx.coroutines.Job) {
        val before=installedExact(file,fd,identity,target.bytes)
        demand(Os.lseek(fd,0L,OsConstants.SEEK_SET)==0L)
        val md=java.security.MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(32768)
        var count=0L
        while(count<target.bytes){
            if(!job.isActive)throw CancellationException("Install reconciliation canceled")
            val wanted=minOf(buffer.size.toLong(),target.bytes-count).toInt()
            val got=Os.read(fd,buffer,0,wanted)
            demand(got in 1..wanted)
            md.update(buffer,0,got);count+=got
        }
        demand(Os.read(fd,buffer,0,1)==0)
        val after=installedExact(file,fd,identity,target.bytes)
        demand(before.st_mtime==after.st_mtime&&before.st_ctime==after.st_ctime&&
            md.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==target.sha256)
    }

    private fun reconcileOwned(retained:StartupAnchor,job:kotlinx.coroutines.Job):RestartResult {
        val record=retained.observed.record
        val opened=retained.root
        val anchor=retained.marker
        val identity=retained.identity
        var apk:FileDescriptor?=null
        var terminal:Throwable?=null
        var cleared=false
        var anchorRefused=false
        var closeFailed=false
        try {
            if(!job.isActive)throw CancellationException("Install reconciliation canceled")
            val expectedBytes=retained.bytes
            demand(OriginalInstallFence.encode(record)?.contentEquals(expectedBytes)==true)
            val session=record.session?:throw IOException("Install reconciliation unavailable")
            // Native first-observation inode and parent/root are still
            // pinned. Replaced equal-byte path is rejected before installed
            // inspection or any effect; never reopen a replacement marker.
            try{demand(read(opened,anchor,identity).contentEquals(expectedBytes))}
            catch(e:CancellationException){throw e}
            catch(e:Exception){anchorRefused=true;throw e}
            val observed=installedIdentity(record)
            val base=installedBase()
            val prior=Os.lstat(base.path)
            demand(OsConstants.S_ISREG(prior.st_mode)&&prior.st_size==record.target.bytes&&prior.st_nlink>=1L)
            val apkIdentity=node(prior)
            val pinned=Os.open(base.path,readFlags,0);apk=pinned
            installedHash(base,pinned,apkIdentity,record.target,job)
            val installer=app.packageManager.packageInstaller
            demand(installer.getSessionInfo(session.id)==null)
            demand(installedIdentity(record)==observed&&installedBase()==base)
            // Same exact installed inode and bytes twice, exact known
            // Session read-only only. No enumeration or abandon.
            installedHash(base,pinned,apkIdentity,record.target,job)
            demand(installer.getSessionInfo(session.id)==null)
            demand(installedIdentity(record)==observed&&installedBase()==base)
            installedExact(base,pinned,apkIdentity,record.target.bytes)
            demand(read(opened,anchor,identity).contentEquals(expectedBytes))
            if(!job.isActive)throw CancellationException("Install reconciliation canceled")
            // Sole marker retirement after complete positive evidence.
            Os.remove(path(opened).path)
            demand(readDetached(opened,anchor,identity,expectedBytes))
            Os.fsync(opened.fd)
            demand(readDetached(opened,anchor,identity,expectedBytes))
            installedExact(base,pinned,apkIdentity,record.target.bytes)
            demand(installedIdentity(record)==observed&&installedBase()==base)
            demand(readDetached(opened,anchor,identity,expectedBytes))
            cleared=true
        }catch(t:Throwable){terminal=t}
        finally {
            try{apk?.let{Os.close(it)}}catch(t:Throwable){closeFailed=true;terminal=higher(terminal,t)}
            try{Os.close(anchor)}catch(t:Throwable){closeFailed=true;terminal=higher(terminal,t)}
            try{Os.close(opened.fd)}catch(t:Throwable){closeFailed=true;terminal=higher(terminal,t)}
            try{Os.close(opened.parentFd)}catch(t:Throwable){closeFailed=true;terminal=higher(terminal,t)}
        }
        val t=terminal
        if(t is Error||t is CancellationException)throw t
        return when {
            t==null&&cleared->RestartResult.RETIRED
            anchorRefused&&!closeFailed->RestartResult.ANCHOR_REFUSED
            else->RestartResult.HELD
        }
    }

    /**
     * One deliberate creation, exact exclusive filename. Any failure leaves
     * existing/unknown marker untouched; no Session may be allocated.
     */
    fun begin(expected:OriginalInstallFence.WorkerAuthority,record:OriginalInstallFence.Record):Lease? =
        access.run<Lease?>(expected,null){beginOwned(record)}

    private fun beginOwned(record:OriginalInstallFence.Record):Lease? {
        if(attempted||admittedObservation.held||retainedStartup!=null)return null
        attempted=true
        if(record.phase!=OriginalInstallFence.Phase.CREATING){admittedObservation.hold();return null}
        val bytes=OriginalInstallFence.encode(record)?:run{admittedObservation.hold();return null}
        var r:Root?=null
        var fd:FileDescriptor?=null
        var anchor:FileDescriptor?=null
        try {
            val opened=root();r=opened
            demand(absent(opened))
            // Framework noBackupFilesDir may have just created this leaf.
            // Its entry in the exact pinned app parent must be durable before
            // any marker can authorize a later Session allocation.
            exact(opened)
            Os.fsync(opened.parentFd)
            exact(opened)
            demand(absent(opened))
            val f=Os.open(path(opened).path,writeFlags or OsConstants.O_CREAT or OsConstants.O_EXCL,0x180);fd=f
            val initial=Os.fstat(f);demand(regular(initial)&&initial.st_size==0L)
            val identity=node(initial)
            exactFile(opened,f,identity)
            val pinned=Os.open(path(opened).path,readFlags,0);anchor=pinned
            demand(exactFile(opened,pinned,identity).st_size==0L)
            write(opened,f,pinned,identity,bytes,bytes)
            // Transfer these exact descriptors to the single worker lease.
            return Lease(opened.file,opened.fd,opened.identity.dev,opened.identity.ino,
                opened.parent,opened.parentFd,opened.parentIdentity.dev,opened.parentIdentity.ino,
                opened.canonicalFile,opened.canonicalParent,f,pinned,identity.dev,identity.ino,record)
        } catch(t:Throwable) {
            admittedObservation.hold()
            var terminal=t
            try{fd?.let{Os.close(it)}}catch(close:Throwable){terminal=higher(terminal,close)}
            try{anchor?.let{Os.close(it)}}catch(close:Throwable){terminal=higher(terminal,close)}
            try{r?.let{Os.close(it.fd)}}catch(close:Throwable){terminal=higher(terminal,close)}
            try{r?.let{Os.close(it.parentFd)}}catch(close:Throwable){terminal=higher(terminal,close)}
            if(terminal is Error||terminal is CancellationException)throw terminal
            return null
        }
    }

    /** Same worker only; raw descriptors and paths never exposed. */
    inner class Lease internal constructor(file:File,rootFd:FileDescriptor,rootDev:Long,rootIno:Long,
        parent:File,parentFd:FileDescriptor,parentDev:Long,parentIno:Long,canonicalFile:File,canonicalParent:File,
        markerFd:FileDescriptor,readAnchor:FileDescriptor,
        markerDev:Long,markerIno:Long,
        first:OriginalInstallFence.Record) {
        private val r=Root(file,rootFd,Node(rootDev,rootIno),parent,parentFd,Node(parentDev,parentIno),canonicalFile,canonicalParent)
        private val identity=Node(markerDev,markerIno)
        private var f:FileDescriptor?=markerFd
        private var anchor:FileDescriptor?=readAnchor
        private val initial=first
        private var rootOpen=true
        private var parentOpen=true
        private var record=first
        private val token=Any()
        private var uncertain=false
        private var boundStager:AndroidOriginalSessionStager?=null
        private var created:OriginalInstallFence.Created?=null
        private var retired:OriginalInstallFence.SourceRetired?=null
        private var reserved:OriginalInstallFence.CommitReservation?=null
        private var clearedProof:OriginalInstallFence.ClearedBeforeCommit?=null
        fun cleanupUnconfirmed(expected:OriginalInstallFence.WorkerAuthority):Boolean=
            access.run(expected,true){uncertain||admittedObservation.held}
        fun currentRecord(expected:OriginalInstallFence.WorkerAuthority):OriginalInstallFence.Record?=
            access.run<OriginalInstallFence.Record?>(expected,null){if(uncertain||admittedObservation.held||!rootOpen||!parentOpen||f==null||anchor==null)null else record}

        /** Append exactly next phase, durable readback, no hidden retry. */
        private fun refuse():Boolean {uncertain=true;admittedObservation.hold();return false}
        private fun advance(next:OriginalInstallFence.Record):Boolean {
            if(uncertain||admittedObservation.held||!rootOpen||!parentOpen)return refuse()
            val fd=f?:return refuse()
            val pinned=anchor?:return refuse()
            val suffix=OriginalInstallFence.next(record,next)?:return refuse()
            val before=OriginalInstallFence.encode(record)?:return refuse()
            val after=OriginalInstallFence.encode(next)?:return refuse()
            return try {
                demand(read(r,pinned,identity).contentEquals(before))
                write(r,fd,pinned,identity,suffix,after)
                record=next
                true
            }catch(t:Throwable){
                refuse()
                if(t is Error||t is CancellationException)throw t
                false
            }
        }

        private inline fun <T> mint(block:()->T):T = try{block()}catch(t:Throwable){refuse();throw t}

        internal fun bindStager(worker:OriginalInstallFence.WorkerAuthority,stager:AndroidOriginalSessionStager):Boolean=
            access.run(worker,false){
                if(uncertain||admittedObservation.held||boundStager!=null||record!==initial||
                    !stager.belongsTo(this,worker,initial))return@run false
                boundStager=stager
                true
            }

        internal fun isBoundStager(worker:OriginalInstallFence.WorkerAuthority,stager:AndroidOriginalSessionStager):Boolean=
            access.run(worker,false){!uncertain&&!admittedObservation.held&&boundStager===stager}

        internal fun ownsCreated(worker:OriginalInstallFence.WorkerAuthority,expected:OriginalInstallFence.Created):Boolean=
            access.run(worker,false){!uncertain&&!admittedObservation.held&&boundStager!=null&&created===expected}

        internal fun ownsReservation(worker:OriginalInstallFence.WorkerAuthority,expected:OriginalInstallFence.CommitReservation):Boolean=
            access.run(worker,false){!uncertain&&!admittedObservation.held&&boundStager!=null&&reserved===expected}

        fun markCreated(worker:OriginalInstallFence.WorkerAuthority,next:OriginalInstallFence.Record):OriginalInstallFence.Created? =
            access.run<OriginalInstallFence.Created?>(worker,null){
                if(next.phase!=OriginalInstallFence.Phase.CREATED||created!=null){refuse();return@run null}
                if(!advance(next))return@run null
                mint{OriginalInstallFence.Created(next,token).also{created=it}}
            }

        /**
         * Trusted actual worker only, after same exact Inspector's verified
         * physical source retirement. This adapter binds the durable witness,
         * not an independent proof of prior source deletion.
         */
        fun markSourceRetired(worker:OriginalInstallFence.WorkerAuthority,expected:OriginalInstallFence.Created,
            retirement:OriginalPrivateFileStage.RetirementWitness,next:OriginalInstallFence.Record):OriginalInstallFence.SourceRetired? =
            access.run<OriginalInstallFence.SourceRetired?>(worker,null){
                if(created!==expected||retired!=null||next.phase!=OriginalInstallFence.Phase.SOURCE_RETIRED||
                    retirement.source.bytes!=next.target.bytes||retirement.source.sha256!=next.target.sha256){refuse();return@run null}
                if(!advance(next))return@run null
                mint{OriginalInstallFence.SourceRetired(next,expected,retirement).also{retired=it}}
            }

        /** A reservation is a restart-risk witness, not a commit permit. */
        fun reserveCommit(worker:OriginalInstallFence.WorkerAuthority,expected:OriginalInstallFence.SourceRetired,
            next:OriginalInstallFence.Record):OriginalInstallFence.CommitReservation? =
            access.run<OriginalInstallFence.CommitReservation?>(worker,null){
                if(retired!==expected||next.phase!=OriginalInstallFence.Phase.COMMIT_RESERVED){refuse();return@run null}
                if(!advance(next))return@run null
                mint{OriginalInstallFence.CommitReservation(next,expected).also{reserved=it}}
            }

        /**
         * Only exact native known-no-call cleanup and exact source retirement.
         * No restart clear, arbitrary path or generic boolean waiver.
         */
        fun clearBeforeCommit(worker:OriginalInstallFence.WorkerAuthority,
            cleanup:AndroidOriginalSessionStager.CleanupWitness,
            retirement:OriginalPrivateFileStage.RetirementWitness):OriginalInstallFence.ClearedBeforeCommit? =
            access.run<OriginalInstallFence.ClearedBeforeCommit?>(worker,null){
                if(uncertain||admittedObservation.held||!rootOpen||!parentOpen||
                    cleanup.marker!==this||cleanup.initial!==initial||cleanup.source!==retirement.source||
                    retirement.source.bytes!=record.target.bytes||retirement.source.sha256!=record.target.sha256){
                    refuse();return@run null
                }
                val known=if(record.phase==OriginalInstallFence.Phase.CREATING)
                    cleanup.noAllocation&&cleanup.created==null&&cleanup.session==null
                else !cleanup.noAllocation&&created!=null&&cleanup.created===created&&cleanup.session==record.session
                if(!known||retired?.let{it.retirement!==retirement}==true){refuse();return@run null}
                val writer=f
                val pinned=anchor
                val bytes=OriginalInstallFence.encode(record)
                val issuer=boundStager
                if(writer==null||pinned==null||bytes==null||issuer==null){refuse();return@run null}
                // The exact native stager must have issued and consume its
                // one-use terminal proof, bound to its own Inspector's actual
                // retirement reference. Matching fields are insufficient.
                val issued=try{issuer.consumeCleanup(cleanup,retirement)}catch(t:Throwable){refuse();throw t}
                if(!issued){refuse();return@run null}
                try {
                    demand(read(r,pinned,identity).contentEquals(bytes))
                    exactFile(r,writer,identity)
                    // No writable descriptor remains before unlink. The
                    // independent exact RO anchor pins the inode through fsync.
                    f=null
                    Os.close(writer)
                    demand(read(r,pinned,identity).contentEquals(bytes))
                    Os.remove(path(r).path)
                    demand(readDetached(r,pinned,identity,bytes))
                    Os.fsync(r.fd)
                    demand(readDetached(r,pinned,identity,bytes))
                    closeOwned()
                    if(uncertain||admittedObservation.held)null
                    else OriginalInstallFence.ClearedBeforeCommit(record,cleanup.created,cleanup.session,retirement,token)
                        .also{clearedProof=it}
                }catch(t:Throwable){
                    refuse()
                    // Never retry unlink or a previously attempted FD close.
                    var terminal=t
                    try{closeOwned()}catch(close:Throwable){terminal=higher(terminal,close)}
                    if(terminal is Error||terminal is CancellationException)throw terminal
                    null
                }
            }

        internal fun consumeCleared(worker:OriginalInstallFence.WorkerAuthority,
            expected:OriginalInstallFence.ClearedBeforeCommit):Boolean=access.run(worker,false){
            if(clearedProof!==expected||uncertain||admittedObservation.held||rootOpen||parentOpen||
                f!=null||anchor!=null)return@run false
            clearedProof=null
            true
        }

        /** Close each known descriptor at most once, never delete on close. */
        fun close(worker:OriginalInstallFence.WorkerAuthority):Boolean=access.run(worker,false){
            if(!rootOpen&&!parentOpen&&f==null&&anchor==null)return@run false
            closeOwned()
            !uncertain&&!admittedObservation.held
        }

        private fun closeOwned(){
            var error:Throwable?=null
            val fd=f;f=null
            if(fd!=null)try{Os.close(fd)}catch(t:Throwable){error=t;refuse()}
            val pinned=anchor;anchor=null
            if(pinned!=null)try{Os.close(pinned)}catch(t:Throwable){error=higher(error,t);refuse()}
            if(rootOpen){
                rootOpen=false
                try{Os.close(r.fd)}catch(t:Throwable){error=higher(error,t);refuse()}
            }
            if(parentOpen){
                parentOpen=false
                try{Os.close(r.parentFd)}catch(t:Throwable){error=higher(error,t);refuse()}
            }
            error?.let{throw it}
        }
    }
}
