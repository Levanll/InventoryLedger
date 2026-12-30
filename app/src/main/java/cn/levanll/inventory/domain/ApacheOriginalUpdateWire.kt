package cn.levanll.inventory.domain

import org.apache.hc.core5.http.ClassicHttpResponse
import org.apache.hc.core5.http.HttpVersion
import org.apache.hc.core5.http.config.Http1Config
import org.apache.hc.core5.http.impl.io.DefaultBHttpClientConnection
import org.apache.hc.core5.http.impl.io.DefaultHttpResponseParserFactory
import org.apache.hc.core5.http.impl.io.SocketHolder
import org.apache.hc.core5.http.message.LazyLineParser
import org.apache.hc.core5.http.message.BasicClassicHttpRequest
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.URI
import java.net.UnknownHostException
import javax.net.ssl.SSLContext
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Inactive concrete classic HTTP/1.1 wire. One instance belongs to precisely
 * one check/download attempt. No production caller, no arbitrary URL API,
 * no caller-provided SSL settings. Later owner integration must retain this
 * exact instance through physical drain and cancel it on revocation.
 */
internal class ApacheOriginalUpdateWire(private val current: () -> Boolean) :
    AndroidOriginalUpdateRuntime.CheckWire {

    companion object {
        private val base = "https://github.com/Levanll/InventoryLedger/releases/download/"
        private val version = """(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})"""
        private val descriptor = Regex("v" + version + "/" + OriginalUpdateTrust.DESCRIPTOR_NAME.replace(".", "\\."))
        private val apk = Regex("v" + version + "/InventoryLedger-" + version + "\\.apk")
        // No new native attempt may use a possibly blocked scheduler/physical close.
        private val processUnconfirmed = AtomicBoolean()
        private val timer = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "inventory-update-deadline").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }

        internal fun admitted(request: OriginalBoundedTransport.Request): Boolean {
            if (request.method != "GET" || request.url.length !in 1..8192) return false
            return when (request.purpose) {
                OriginalBoundedTransport.Purpose.LATEST -> request.url == OriginalUpdateTrust.LATEST_URL
                OriginalBoundedTransport.Purpose.DESCRIPTOR -> request.url.startsWith(base) &&
                    descriptor.matches(request.url.removePrefix(base))
                OriginalBoundedTransport.Purpose.APK -> request.url.startsWith(base) &&
                    apk.matches(request.url.removePrefix(base)) &&
                    request.url.substringAfterLast("/").removePrefix("InventoryLedger-").removeSuffix(".apk") ==
                        request.url.removePrefix(base).substringBefore("/").removePrefix("v")
                OriginalBoundedTransport.Purpose.DESCRIPTOR_CDN,
                OriginalBoundedTransport.Purpose.APK_CDN -> OriginalUpdateTrust.admittedAssetRedirect(request.url)
            }
        }

        /** Exact direct system routing only; configured/ambiguous proxies never bypassed. */
        internal fun firstProxy(proxies:List<Proxy>):Proxy {
            if(proxies.size!=1)throw IOException("update proxy unsupported")
            val p=proxies[0]
            if(p.type()!=Proxy.Type.DIRECT||p.address()!=null)throw IOException("update proxy unsupported")
            return Proxy.NO_PROXY
        }

        internal fun directLatestRoute():Boolean=try{
            val selector=ProxySelector.getDefault()?:throw IOException("update proxy unavailable")
            firstProxy(selector.select(URI(OriginalUpdateTrust.LATEST_URL))?:throw IOException("update proxy unavailable"))
            true
        }catch(e:java.util.concurrent.CancellationException){throw e}catch(_:Exception){false}

        internal fun http1Config(): Http1Config = Http1Config.custom()
            .setVersion(HttpVersion.HTTP_1_1)
            .setBufferSize(8192)
            .setMaxLineLength(8192)
            .setMaxHeaderCount(128)
            .setMaxEmptyLineCount(4)
            .build()
    }



    /**
     * The exact platform TLS setup shared with isolated synthetic Android
     * verification. No trust manager, URL, DNS, or socket ownership injection.
     * The caller already owns the connected raw socket and retains both
     * handles separately. A layered socket is returned before configuration
     * or handshake so the caller can always close the acquired handle.
     */
    internal object PlatformTls {
        fun create(raw:Socket,host:String):Socket =
            SSLContext.getInstance("TLS").apply{init(null,null,null)}
                .socketFactory.createSocket(raw,host,443,false)

        fun configure(wrapped:SSLSocket,host:String):List<String>{
            wrapped.useClientMode=true
            wrapped.soTimeout=8000
            val protocols=wrapped.supportedProtocols.filter{it=="TLSv1.2"||it=="TLSv1.3"}
            if(protocols.isEmpty())throw IOException("update TLS unavailable")
            val parameters=wrapped.sslParameters
            parameters.protocols=protocols.toTypedArray()
            parameters.endpointIdentificationAlgorithm="HTTPS"
            parameters.serverNames=listOf(SNIHostName(host))
            wrapped.sslParameters=parameters
            if(wrapped.sslParameters.endpointIdentificationAlgorithm!="HTTPS"||
                wrapped.sslParameters.serverNames?.singleOrNull()!=SNIHostName(host))
                throw IOException("update TLS unavailable")
            return protocols
        }

        fun verifySession(wrapped:SSLSocket,protocols:List<String>){
            if(!wrapped.session.isValid||wrapped.session.protocol !in protocols)
                throw IOException("update TLS unavailable")
        }
    }

    /**
     * One response's raw decrypted HTTP header witness. Core receives the
     * original bytes unchanged, including body bytes in the same read.
     * Reject unsupported syntax before Core normalizes headers.
     * The underlying TLS stream remains closed only by its owning worker.
     */
    internal class HeaderWitness(private val source:InputStream):InputStream(){
        private val line=StringBuilder()
        private var total=0
        private var cr=false
        private var status=false
        private var leading=0
        private var fields=0
        var complete=false
            private set

        private fun check(ok:Boolean){if(!ok)throw IOException("update raw header refused")}
        private fun observe(value:Int){
            if(complete)return
            check(value in 0..255)
            check(++total<=65536)
            if(cr){
                check(value==10)
                cr=false
                if(!status&&line.isEmpty()){
                    // Core maxEmptyLineCount=4 includes the status iteration.
                    check(++leading<=3)
                }else if(!status){
                    check(Regex("HTTP/1\\.[01] [0-9]{3}( [\\x20-\\x7e]*)?").matches(line))
                    status=true
                }else if(line.isEmpty()){
                    complete=true
                }else{
                    val colon=line.indexOf(":")
                    check(colon>0 && line.substring(0,colon).all{
                        it in 'A'..'Z'||it in 'a'..'z'||it in '0'..'9'||
                            it in "!#$%&'*+-.^_|~"||it.code==96
                    })
                    // No obs-fold. Core's 128 cap is exclusive.
                    check(++fields<128)
                }
                line.setLength(0)
            }else if(value==13){
                cr=true
            }else{
                check(value==9||value in 32..126)
                check(line.length<8192)
                line.append(value.toChar())
            }
        }
        override fun read():Int{
            val n=source.read()
            if(n<0)check(complete) else observe(n)
            return n
        }
        override fun read(b:ByteArray,off:Int,len:Int):Int{
            val n=source.read(b,off,len)
            if(n<0)check(complete)
            else for(i in off until off+n){
                if(complete)break
                observe(b[i].toInt() and 255)
            }
            return n
        }
    }

    /** Actual shared Core connection with explicit parser configuration. */
    internal class FramedConnection private constructor(config:Http1Config):
        DefaultBHttpClientConnection(config,null,null,null,null,null,
            DefaultHttpResponseParserFactory(config,LazyLineParser.INSTANCE,null)){
        constructor():this(http1Config())
        private lateinit var witness:HeaderWitness
        fun bindOwnedStreams(socket:Socket,input:InputStream,output:OutputStream){
            check(!::witness.isInitialized)
            witness=HeaderWitness(input)
            // Core SocketHolder lazily caches precisely these streams. No
            // extra network socket, TLS wrapper, or body replay is created.
            super.bind(object:SocketHolder(socket){
                override fun getInputStream(socket:Socket):InputStream=witness
                override fun getOutputStream(socket:Socket):OutputStream=output
            })
        }
        private fun demand(ok:Boolean){if(!ok)throw IOException("update framing refused")}
        fun receiveFramed():ClassicHttpResponse{
            val response=receiveResponseHeader()
            demand(witness.complete)
            demand(response.version==HttpVersion.HTTP_1_1||response.version==HttpVersion.HTTP_1_0)
            demand(response.headers.size<128)
            demand(!response.containsHeader("Transfer-Encoding"))
            val enc=response.getHeaders("Content-Encoding")
            demand(enc.isEmpty()||enc.size==1&&enc[0].value=="identity")
            val lengths=response.getHeaders("Content-Length")
            demand(lengths.size==1&&lengths[0].value.matches(Regex("0|[1-9][0-9]{0,18}")))
            val length=lengths[0].value.toLongOrNull()?:throw IOException("update framing refused")
            demand(length in 0L..OriginalUpdateTrust.MAX_APK_BYTES&&
                ((response.code==200&&length>0)||(response.code==302&&length==0L)))
            receiveResponseEntity(response)
            val entity=response.entity?:throw IOException("update framing refused")
            demand(!entity.isChunked&&entity.contentLength==length)
            return response
        }
    }

    /** Mutated only under the exact attempt lock. No cancellation retries. */
    internal class DrainLifecycle {
        private enum class TimerState { PENDING, RUNNING, DONE, DISARMED }
        private var timer = TimerState.PENDING
        private var cancelIssued = false
        private var cancelInFlight = false
        fun beginCancel(): Boolean {
            if (cancelIssued) return false
            cancelIssued = true
            cancelInFlight = true
            return true
        }
        fun endCancel() { cancelInFlight = false }
        fun beginTimer(): Boolean {
            if (timer != TimerState.PENDING) return false
            timer = TimerState.RUNNING
            return true
        }
        fun endTimer() { timer = TimerState.DONE }
        fun disarm() { if (timer == TimerState.PENDING) timer = TimerState.DISARMED }
        fun undrained(): Boolean = cancelInFlight || timer == TimerState.RUNNING
    }
    private class Active(val raw:Socket,val deadline:Long) {
        val rawCloseAttempted=AtomicBoolean()
        var timeout: ScheduledFuture<*>? = null
        val drain = DrainLifecycle()
    }
    private val lock = Any()
    private var active: Active? = null
    private var stopped = false
    private val cleanupEvidence = CleanupEvidence { processUnconfirmed.set(true) }

    /** Sticky, owner must inspect after actual drain even when D1 returns null. */
    override val cleanupUnconfirmed: Boolean get() = cleanupEvidence.unconfirmed || processUnconfirmed.get()

    private fun demand(ok: Boolean) {
        if (!ok) throw IOException("update transport refused")
    }

    private fun requireCurrent(a: Active) {
        demand(synchronized(lock) { !stopped && !processUnconfirmed.get() && active === a && System.nanoTime() - a.deadline < 0 })
        demand(current())
        demand(synchronized(lock) { !stopped && !processUnconfirmed.get() && active === a && System.nanoTime() - a.deadline < 0 })
    }

    /**
     * Response reads and Response.close are serialized by the actual owning
     * worker. Only exact attempt revocation/deadline calls Wire.close across
     * threads; it cancels the request, not the Response or Client. Record the
     * actual cancel in flight before leaving the lock, never retry it.
     */
    private fun cancelExact(a: Active) {
        val admitted = synchronized(lock) {
            active === a && a.drain.beginCancel()
        }
        if (!admitted) return
        try {
            closeRaw(a)
        } finally {
            synchronized(lock) { a.drain.endCancel() }
        }
    }

    override fun close() {
        val a = synchronized(lock) { stopped = true; active }
        a?.let(::cancelExact)
    }

    private fun expire(a: Active) {
        val owned = synchronized(lock) {
            if (active !== a || !a.drain.beginTimer()) false
            else { stopped = true; true }
        }
        if (!owned) return
        try {
            cancelExact(a)
        } finally {
            synchronized(lock) { a.drain.endTimer() }
        }
    }

    private fun disarm(a: Active) {
        // Mark pending callback disarmed under the same lock used for
        // admission. Even if timer task starts just after cancel(false), it
        // sees DISARMED and cannot invoke the request. RUNNING is not joined.
        synchronized(lock) {
            a.drain.disarm()
        }
        a.timeout?.cancel(false)
    }

    private fun release(a: Active, clean: Boolean) {
        synchronized(lock) {
            if (a.drain.undrained()) cleanupEvidence.mark()
            if (!clean || cleanupEvidence.unconfirmed || processUnconfirmed.get()) stopped = true
            if (active === a) active = null else { cleanupEvidence.mark(); stopped = true }
        }
    }

    /** Shared actual close accounting with offline synthetic action tests. */
    internal class CleanupEvidence(private val onUnconfirmed: () -> Unit = {}) {
        private val uncertain = AtomicBoolean()
        val unconfirmed: Boolean get() = uncertain.get()
        fun mark() {
            uncertain.set(true)
            onUnconfirmed()
        }
        fun effect(block: () -> Unit) {
            try { block() } catch (t: Throwable) {
                mark()
                throw t
            }
        }
        internal class Result(val reusableAttempt: Boolean, val failure: Throwable?)
        fun finish(complete: Boolean, original: Throwable?, vararg actions: () -> Unit): Result {
            var failure = original
            for (action in actions) {
                try { effect(action) } catch (t: Throwable) {
                    if (failure == null || rank(t) > rank(failure!!)) failure = t
                }
            }
            return Result(complete && failure == null && !unconfirmed, failure)
        }
        companion object {
            fun rank(t: Throwable): Int = when (t) {
                is Error -> 3
                is java.util.concurrent.CancellationException -> 2
                else -> 1
            }
        }
    }

    /** The raw socket is the one interruptible owned connection. Never retry close. */
    private fun closeRaw(a:Active){
        if(a.rawCloseAttempted.compareAndSet(false,true))cleanupEvidence.effect{a.raw.close()}
    }
    private fun cleanup(a:Active,tls:SSLSocket?,complete:Boolean,original:Throwable?=null){
        val result=cleanupEvidence.finish(complete,original,
            {if(!complete||original!=null)cancelExact(a)},
            {tls?.close()},
            {closeRaw(a)},
            {disarm(a)})
        release(a,result.reusableAttempt)
        result.failure?.let{throw it}
    }

    override fun open(request:OriginalBoundedTransport.Request):OriginalBoundedTransport.Response {
        demand(!processUnconfirmed.get()&&admitted(request)&&current())
        val uri=try{URI(request.url)}catch(_:java.net.URISyntaxException){throw IOException("update URI refused")}
        val host=uri.host?:throw IOException("update URI refused")
        demand(uri.scheme=="https"&&uri.userInfo==null&&uri.fragment==null&&uri.port in listOf(-1,443)&&
            uri.toASCIIString()==request.url)
        val seconds=if(request.purpose==OriginalBoundedTransport.Purpose.APK||
            request.purpose==OriginalBoundedTransport.Purpose.APK_CDN)180L else 30L
        // Check direct routing before creating any actual connection. A configured
        // or ambiguous proxy is unsupported, never silently bypassed.
        val selector=ProxySelector.getDefault()?:throw IOException("update proxy unavailable")
        firstProxy(selector.select(uri)?:throw IOException("update proxy unavailable"))
        demand(current())
        val a=Active(Socket(Proxy.NO_PROXY),System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds))
        try{synchronized(lock){demand(!stopped&&!processUnconfirmed.get()&&active==null);active=a}}
        catch(t:Throwable){
            val result=cleanupEvidence.finish(false,t,{closeRaw(a)})
            result.failure?.let{throw it};throw t
        }
        var tls:SSLSocket?=null
        try{
            try{a.timeout=timer.schedule({expire(a)},seconds,TimeUnit.SECONDS)}
            catch(t:Throwable){cleanupEvidence.mark();throw t}
            requireCurrent(a)
            val addresses=InetAddress.getAllByName(host)
            requireCurrent(a)
            val address=addresses.firstOrNull()?:throw UnknownHostException("update DNS unavailable")
            // Re-observe the actual system routing policy before the one TCP
            // connection; no alternate address or proxy fallback.
            val fresh=ProxySelector.getDefault()?:throw IOException("update proxy unavailable")
            firstProxy(fresh.select(uri)?:throw IOException("update proxy unavailable"))
            requireCurrent(a)
            a.raw.soTimeout=8000
            a.raw.connect(InetSocketAddress(address,443),8000)
            requireCurrent(a)
            // Platform default trust, no supplied trust manager/certificate or
            // global mutable SSL factory, hostname ID and SNI set before handshake.
            val created=try{PlatformTls.create(a.raw,host)}
            catch(t:Throwable){cleanupEvidence.mark();throw t}
            if(created !is SSLSocket){cleanupEvidence.effect{created.close()};throw IOException("update TLS unavailable")}
            val wrapped=created
            tls=wrapped
            val protocols=PlatformTls.configure(wrapped,host)
            requireCurrent(a)
            wrapped.startHandshake()
            requireCurrent(a)
            PlatformTls.verifySession(wrapped,protocols)
            // No HttpClient5, interceptors, proxy tunnel, compression, auth,
            // redirects, connection reuse or retry. Core5 only writes one GET,
            // reads one header, then creates a bounded fixed-length entity.
            val conn=FramedConnection()
            conn.bindOwnedStreams(wrapped,wrapped.inputStream,wrapped.outputStream)
            val path=uri.rawPath+(uri.rawQuery?.let{"?$it"}?:"")
            val get=BasicClassicHttpRequest("GET",path).apply{
                version=HttpVersion.HTTP_1_1
                for((name,value) in request.headers)setHeader(name,value)
                setHeader("Host",host)
                setHeader("Connection","close")
            }
            demand(get.requestUri==path&&!get.containsHeader("Authorization")&&!get.containsHeader("Cookie")&&
                !get.containsHeader("Proxy-Authorization"))
            requireCurrent(a)
            conn.sendRequestHeader(get)
            conn.flush()
            requireCurrent(a)
            val response=conn.receiveFramed()
            requireCurrent(a)
            val observedHeaders=response.headers.map{OriginalBoundedTransport.Header(it.name,it.value)}
            val entity=response.entity?:throw IOException("update framing refused")
            val stream=entity.content
            val observedStatus=response.code
            return object:OriginalBoundedTransport.Response {
                private var eof=false
                private var closed=false
                override val status=observedStatus
                override val headers=observedHeaders
                override val body:InputStream=object:InputStream(){
                    private fun checked(read:()->Int):Int {
                        demand(!closed)
                        requireCurrent(a)
                        val n=read()
                        requireCurrent(a)
                        if(n==-1)eof=true
                        return n
                    }
                    override fun read():Int=checked{stream.read()}
                    override fun read(b:ByteArray,off:Int,len:Int):Int=checked{stream.read(b,off,len)}
                }
                override fun close(){
                    demand(!closed);closed=true
                    // Core has no pool; close exact physical sockets, never
                    // drain an untrusted entity on close or reopen a route.
                    cleanup(a,wrapped,eof)
                }
            }
        }catch(t:Throwable){
            cleanup(a,tls,false,t)
            throw t
        }
    }
}
