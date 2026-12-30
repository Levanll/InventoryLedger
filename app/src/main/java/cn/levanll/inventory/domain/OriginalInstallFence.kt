package cn.levanll.inventory.domain

import java.nio.charset.StandardCharsets

/**
 * Durable restart fence grammar. Any observed bytes which are not exactly
 * one of these bounded prefixes are Unknown and block the updater. A marker
 * is a risk witness, never authorization to enumerate/abandon a session.
 */
internal object OriginalInstallFence {
    const val MAX_BYTES = 768

    /** Exact logical worker capability; no application/UI caller receives an FD. */
    class WorkerAuthority internal constructor()
    /**
     * Nonreentrant admission around each synchronous native marker operation.
     * A coroutine may resume on another thread between calls; the same exact
     * authority may operate sequentially, never concurrently or reentrantly.
     */
    class WorkerAccess(private val owner:WorkerAuthority) {
        private val busy=java.util.concurrent.atomic.AtomicBoolean()
        fun <T> run(expected:WorkerAuthority,refused:T,block:()->T):T {
            if(expected!==owner||!busy.compareAndSet(false,true))return refused
            try{return block()}finally{busy.set(false)}
        }
    }
    private val version = Regex("""(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})""")
    private val sha = Regex("[0-9a-f]{64}")
    private val number = Regex("0|[1-9][0-9]{0,18}")

    /** Inside the exact WorkerAccess gate only. Once admitted unknown, never retry. */
    class ObservationLatch {
        var held=false
            private set
        fun hold(){held=true}
        fun <T> observe(unknown:T,isUnknown:(T)->Boolean,action:()->T):T {
            if(held)return unknown
            try {
                val value=action()
                if(isUnknown(value))hold()
                return value
            }catch(t:Throwable){hold();throw t}
        }
    }

    data class Target(val fromVersion:String,val fromCode:Long,val version:String,val code:Long,
                      val bytes:Long,val sha256:String)
    data class Session(val id:Int,val createdMillis:Long)
    enum class Phase { CREATING, CREATED, SOURCE_RETIRED, COMMIT_RESERVED }
    data class Record(val target:Target,val phase:Phase,val session:Session?=null)

    private fun parts(v:String)=version.matchEntire(v)?.groupValues?.drop(1)?.map{it.toInt()}
    private fun newer(a:String,b:String):Boolean {
        val x=parts(a)?:return false
        val y=parts(b)?:return false
        for(i in 0..2) if(x[i]!=y[i]) return x[i]>y[i]
        return false
    }
    fun valid(target:Target):Boolean =
        target.fromCode in 1L..2_100_000_000L && target.code in 1L..2_100_000_000L &&
        target.code>target.fromCode && newer(target.version,target.fromVersion) &&
        target.bytes in 1L..OriginalUpdateTrust.MAX_APK_BYTES && sha.matches(target.sha256)
    fun from(checked:OriginalInstallTrust.Checked):Target? =
        Target(checked.installed.versionName,checked.installed.versionCode,
            checked.archive.identity.versionName,checked.archive.identity.versionCode,
            checked.archive.bytes,checked.archive.sha256).takeIf(::valid)

    fun encode(record:Record):ByteArray? {
        if(!valid(record.target)) return null
        val session=record.session
        if(record.phase==Phase.CREATING && session!=null ||
            record.phase!=Phase.CREATING && (session==null || session.id<=0 || session.createdMillis<0L))
            return null
        val t=record.target
        val out=buildString {
            append("inventory-original-install-v1\n")
            append("${t.fromVersion}\n${t.fromCode}\n${t.version}\n${t.code}\n${t.bytes}\n${t.sha256}\nCREATING\n")
            if(session!=null) append("CREATED ${session.id} ${session.createdMillis}\n")
            if(record.phase==Phase.SOURCE_RETIRED || record.phase==Phase.COMMIT_RESERVED)
                append("SOURCE_RETIRED\n")
            if(record.phase==Phase.COMMIT_RESERVED) append("COMMIT_RESERVED\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        return out.takeIf{it.size in 1..MAX_BYTES}
    }

    fun decode(bytes:ByteArray):Record? {
        if(bytes.size !in 1..MAX_BYTES || bytes.last()!=10.toByte() ||
            bytes.any { val c=it.toInt() and 255;c!=10 && c !in 32..126 }) return null
        val lines=bytes.toString(StandardCharsets.US_ASCII).dropLast(1).split('\n')
        if(lines.size !in 8..11 || lines[0]!="inventory-original-install-v1" || lines[7]!="CREATING")return null
        fun count(v:String):Long?=v.takeIf(number::matches)?.toLongOrNull()
        val target=Target(lines[1],count(lines[2])?:return null,lines[3],
            count(lines[4])?:return null,count(lines[5])?:return null,lines[6])
        val record=if(lines.size==8)Record(target,Phase.CREATING) else {
            val p=lines[8].split(' ')
            if(p.size!=3 || p[0]!="CREATED")return null
            val id=count(p[1])?.takeIf{it in 1..Int.MAX_VALUE.toLong()}?.toInt()?:return null
            val created=count(p[2])?:return null
            val phase=when(lines.size) {
                9 -> Phase.CREATED
                10 -> if(lines[9]=="SOURCE_RETIRED")Phase.SOURCE_RETIRED else return null
                11 -> if(lines[9]=="SOURCE_RETIRED"&&lines[10]=="COMMIT_RESERVED")Phase.COMMIT_RESERVED else return null
                else -> return null
            }
            Record(target,phase,Session(id,created))
        }
        return record.takeIf{encode(it)?.contentEquals(bytes)==true}
    }

    /** Typed preliminary restart match only; native bytes and Session proof separate. */
    fun restartTargetMatches(record:Record,identity:OriginalInstallTrust.Identity):Boolean {
        if(record.phase!=Phase.COMMIT_RESERVED||encode(record)==null||
            identity.packageName!=OriginalUpdateTrust.PACKAGE||identity.debuggable||
            identity.versionName!=record.target.version||identity.versionCode!=record.target.code)return false
        return try {
            val signers=identity.signerSha256
            if(signers.size!=1)return false
            val it=signers.iterator()
            it.hasNext()&&it.next()==OriginalUpdateTrust.SIGNER&&!it.hasNext()&&signers.size==1
        }catch(e:java.util.concurrent.CancellationException){throw e}
        catch(_:Exception){false}
    }

    /** Append only exact next state; no overwrite/skip/replay/target substitution. */
    fun next(previous:Record,following:Record):ByteArray? {
        if(previous.target!=following.target || following.phase.ordinal!=previous.phase.ordinal+1 ||
            (previous.session!=null && previous.session!=following.session))return null
        val before=encode(previous)?:return null
        val after=encode(following)?:return null
        if(after.size<=before.size || !after.copyOf(before.size).contentEquals(before))return null
        return after.copyOfRange(before.size,after.size)
    }

    /** These exact referential witnesses are minted by the trusted durable marker adapter. */
    class Created internal constructor(val record:Record,internal val markerToken:Any,
        private val syntheticClearConsumer:((ClearedBeforeCommit)->Boolean)?=null) {
        init { require(record.phase==Phase.CREATED && encode(record)!=null) }
        internal fun consumeSyntheticClear(proof:ClearedBeforeCommit):Boolean=syntheticClearConsumer?.invoke(proof)==true
    }
    class SourceRetired internal constructor(val record:Record,internal val created:Created,
        internal val retirement:OriginalPrivateFileStage.RetirementWitness) {
        internal val source:OriginalPrivateFileStage.Receipt get()=retirement.source
        init {
            require(record.phase==Phase.SOURCE_RETIRED&&next(created.record,record)!=null&&
                source.bytes==record.target.bytes&&source.sha256==record.target.sha256)
        }
    }
    class CommitReservation internal constructor(val record:Record,internal val retired:SourceRetired) {
        init { require(record.phase==Phase.COMMIT_RESERVED&&next(retired.record,record)!=null) }
    }

    /** Exact verified precommit marker deletion, never an install outcome. */
    class ClearedBeforeCommit internal constructor(internal val record:Record,
        internal val created:Created?,internal val session:Session?,
        internal val retirement:OriginalPrivateFileStage.RetirementWitness,
        internal val markerToken:Any)
}
