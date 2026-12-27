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
        val parent:File,val parentFd:FileDescriptor,val parentIdentity:Node)
    private fun root():Root {
        demand(app.packageName==OriginalUpdateTrust.PACKAGE&&app.applicationInfo.uid==uid)
        val file=app.noBackupFilesDir.absoluteFile
        val parent=file.parentFile?:throw IOException("Install marker unavailable")
        // Lexical lstat first; no silent canonical symlink traversal.
        val parentBefore=Os.lstat(parent.path)
        val before=Os.lstat(file.path)
        demand(dir(parentBefore)&&dir(before)&&parent==parent.canonicalFile&&file==file.canonicalFile)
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
            val after=Os.lstat(file.path);val parentAfter=Os.lstat(parent.path)
            val parentPinnedAfter=Os.fstat(parentFd)
            demand(dir(pinned)&&dir(after)&&dir(parentAfter)&&dir(parentPinnedAfter)&&node(before)==node(pinned)&&
                node(after)==node(pinned)&&node(parentAfter)==node(parentPinned)&&
                node(parentPinnedAfter)==node(parentPinned))
            return Root(file,fd,node(pinned),parent,parentFd,node(parentPinned))
        } catch(t:Throwable) {
            var terminal=t
            try{rootFd?.let{Os.close(it)}}catch(close:Throwable){terminal=higher(terminal,close)}
            try{Os.close(parentFd)}catch(close:Throwable){terminal=higher(terminal,close)}
            throw terminal
        }
    }
    private fun exact(root:Root) {
        val parent=Os.lstat(root.parent.path);val parentFd=Os.fstat(root.parentFd)
        val path=Os.lstat(root.file.path);val fd=Os.fstat(root.fd)
        demand(dir(parent)&&dir(parentFd)&&node(parent)==root.parentIdentity&&
            node(parentFd)==root.parentIdentity&&dir(path)&&dir(fd)&&
            node(path)==root.identity&&node(fd)==root.identity)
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
    private fun write(root:Root,fd:FileDescriptor,identity:Node,suffix:ByteArray,whole:ByteArray) {
        exactFile(root,fd,identity)
        var count=0
        while(count<suffix.size){
            val n=Os.write(fd,suffix,count,suffix.size-count)
            demand(n in 1..suffix.size-count);count+=n
        }
        Os.fsync(fd)
        demand(read(root,fd,identity).contentEquals(whole))
        // Directory durability is required even for a newly created name.
        Os.fsync(root.fd)
        demand(read(root,fd,identity).contentEquals(whole))
    }

    /** Read-only startup check; missing means exact ENOENT only. */
    fun observe(expected:OriginalInstallFence.WorkerAuthority):Observation =
        access.run<Observation>(expected,Observation.Unknown){
            admittedObservation.observe<Observation>(Observation.Unknown,{it===Observation.Unknown}){observeOwned()}
        }

    private fun observeOwned():Observation {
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
                val bytes=read(opened,f,node(before))
                val parsed=OriginalInstallFence.decode(bytes)
                if(parsed!=null)result=Observation.Present(parsed)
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

    /**
     * One deliberate creation, exact exclusive filename. Any failure leaves
     * existing/unknown marker untouched; no Session may be allocated.
     */
    fun begin(expected:OriginalInstallFence.WorkerAuthority,record:OriginalInstallFence.Record):Lease? =
        access.run<Lease?>(expected,null){beginOwned(record)}

    private fun beginOwned(record:OriginalInstallFence.Record):Lease? {
        if(attempted||admittedObservation.held)return null
        attempted=true
        if(record.phase!=OriginalInstallFence.Phase.CREATING){admittedObservation.hold();return null}
        val bytes=OriginalInstallFence.encode(record)?:run{admittedObservation.hold();return null}
        var r:Root?=null
        var fd:FileDescriptor?=null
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
            write(opened,f,identity,bytes,bytes)
            // Transfer these exact descriptors to the single worker lease.
            return Lease(opened.file,opened.fd,opened.identity.dev,opened.identity.ino,
                opened.parent,opened.parentFd,opened.parentIdentity.dev,opened.parentIdentity.ino,f,identity.dev,identity.ino,record)
        } catch(t:Throwable) {
            admittedObservation.hold()
            var terminal=t
            try{fd?.let{Os.close(it)}}catch(close:Throwable){terminal=higher(terminal,close)}
            try{r?.let{Os.close(it.fd)}}catch(close:Throwable){terminal=higher(terminal,close)}
            try{r?.let{Os.close(it.parentFd)}}catch(close:Throwable){terminal=higher(terminal,close)}
            if(terminal is Error||terminal is CancellationException)throw terminal
            return null
        }
    }

    /** Same worker only; raw descriptors and paths never exposed. */
    inner class Lease internal constructor(file:File,rootFd:FileDescriptor,rootDev:Long,rootIno:Long,
        parent:File,parentFd:FileDescriptor,parentDev:Long,parentIno:Long,markerFd:FileDescriptor,markerDev:Long,markerIno:Long,
        first:OriginalInstallFence.Record) {
        private val r=Root(file,rootFd,Node(rootDev,rootIno),parent,parentFd,Node(parentDev,parentIno))
        private val identity=Node(markerDev,markerIno)
        private var f:FileDescriptor?=markerFd
        private var rootOpen=true
        private var parentOpen=true
        private var record=first
        private val token=Any()
        private var uncertain=false
        private var created:OriginalInstallFence.Created?=null
        private var retired:OriginalInstallFence.SourceRetired?=null
        fun cleanupUnconfirmed(expected:OriginalInstallFence.WorkerAuthority):Boolean=
            access.run(expected,true){uncertain||admittedObservation.held}
        fun currentRecord(expected:OriginalInstallFence.WorkerAuthority):OriginalInstallFence.Record?=
            access.run<OriginalInstallFence.Record?>(expected,null){if(uncertain||admittedObservation.held||!rootOpen||!parentOpen||f==null)null else record}

        /** Append exactly next phase, durable readback, no hidden retry. */
        private fun refuse():Boolean {uncertain=true;admittedObservation.hold();return false}
        private fun advance(next:OriginalInstallFence.Record):Boolean {
            if(uncertain||admittedObservation.held||!rootOpen||!parentOpen)return refuse()
            val fd=f?:return refuse()
            val suffix=OriginalInstallFence.next(record,next)?:return refuse()
            val before=OriginalInstallFence.encode(record)?:return refuse()
            val after=OriginalInstallFence.encode(next)?:return refuse()
            return try {
                demand(read(r,fd,identity).contentEquals(before))
                write(r,fd,identity,suffix,after)
                record=next
                true
            }catch(t:Throwable){
                refuse()
                if(t is Error||t is CancellationException)throw t
                false
            }
        }

        private inline fun <T> mint(block:()->T):T = try{block()}catch(t:Throwable){refuse();throw t}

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
            source:OriginalPrivateFileStage.Receipt,next:OriginalInstallFence.Record):OriginalInstallFence.SourceRetired? =
            access.run<OriginalInstallFence.SourceRetired?>(worker,null){
                if(created!==expected||retired!=null||next.phase!=OriginalInstallFence.Phase.SOURCE_RETIRED||
                    source.bytes!=next.target.bytes||source.sha256!=next.target.sha256){refuse();return@run null}
                if(!advance(next))return@run null
                mint{OriginalInstallFence.SourceRetired(next,expected,source).also{retired=it}}
            }

        /** A reservation is a restart-risk witness, not a commit permit. */
        fun reserveCommit(worker:OriginalInstallFence.WorkerAuthority,expected:OriginalInstallFence.SourceRetired,
            next:OriginalInstallFence.Record):OriginalInstallFence.CommitReservation? =
            access.run<OriginalInstallFence.CommitReservation?>(worker,null){
                if(retired!==expected||next.phase!=OriginalInstallFence.Phase.COMMIT_RESERVED){refuse();return@run null}
                if(!advance(next))return@run null
                mint{OriginalInstallFence.CommitReservation(next,expected)}
            }

        // No marker deletion API in this inactive slice. Exact verified
        // precommit/no-call or terminal restart reconciliation must be added
        // with the actual native owner; unknown or malformed remains blocked.

        /** Close each known descriptor at most once, never delete on close. */
        fun close(worker:OriginalInstallFence.WorkerAuthority):Boolean=access.run(worker,false){
            if(!rootOpen&&!parentOpen&&f==null)return@run false
            var error:Throwable?=null
            val fd=f;f=null
            if(fd!=null)try{Os.close(fd)}catch(t:Throwable){error=t;refuse()}
            if(rootOpen){
                rootOpen=false
                try{Os.close(r.fd)}catch(t:Throwable){error=higher(error,t);refuse()}
            }
            if(parentOpen){
                parentOpen=false
                try{Os.close(r.parentFd)}catch(t:Throwable){error=higher(error,t);refuse()}
            }
            error?.let{throw it}
            !uncertain&&!admittedObservation.held
        }
    }
}
