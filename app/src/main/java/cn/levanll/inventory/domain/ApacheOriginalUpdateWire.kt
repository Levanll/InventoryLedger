package cn.levanll.inventory.domain

import org.apache.hc.client5.http.DnsResolver
import org.apache.hc.client5.http.classic.methods.HttpGet
import org.apache.hc.client5.http.config.ConnectionConfig
import org.apache.hc.client5.http.config.RequestConfig
import org.apache.hc.client5.http.config.TlsConfig
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse
import org.apache.hc.client5.http.impl.classic.HttpClients
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder
import org.apache.hc.client5.http.protocol.HttpClientContext
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy
import org.apache.hc.client5.http.ssl.HttpsSupport
import org.apache.hc.core5.http.ClassicHttpRequest
import org.apache.hc.core5.http.ClassicHttpResponse
import org.apache.hc.core5.http.ConnectionReuseStrategy
import org.apache.hc.core5.http.HttpHost
import org.apache.hc.core5.http.HttpVersion
import org.apache.hc.core5.http.config.Http1Config
import org.apache.hc.core5.http.impl.io.HttpRequestExecutor
import org.apache.hc.core5.http.io.HttpClientConnection
import org.apache.hc.core5.http.io.HttpResponseInformationCallback
import org.apache.hc.core5.http.io.SocketConfig
import org.apache.hc.core5.http.protocol.HttpContext
import org.apache.hc.core5.io.CloseMode
import org.apache.hc.core5.util.Timeout
import org.slf4j.LoggerFactory
import org.slf4j.helpers.NOPLoggerFactory
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import java.net.UnknownHostException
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

        /** First system choice only; never silently drop SOCKS or try a fallback route. */
        internal fun firstProxy(proxies: List<Proxy>): Proxy {
            val p = proxies.firstOrNull() ?: throw IOException("update proxy unavailable")
            if (p.type() == Proxy.Type.DIRECT && p.address() == null) return Proxy.NO_PROXY
            if (p.type() == Proxy.Type.HTTP) {
                val a = p.address() as? InetSocketAddress ?: throw IOException("update proxy unavailable")
                if (a.hostString.isNotBlank() && a.port in 1..65535) return p
            }
            throw IOException("update proxy unsupported")
        }

        internal fun http1Config(): Http1Config = Http1Config.custom()
            .setVersion(HttpVersion.HTTP_1_1)
            .setBufferSize(8192)
            .setMaxLineLength(8192)
            .setMaxHeaderCount(128)
            .setMaxEmptyLineCount(4)
            .build()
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
    private class Active(val request: HttpGet, val deadline: Long) {
        val getCrossed = AtomicBoolean()
        val connectCrossed = AtomicBoolean()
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
            cleanupEvidence.effect { a.request.cancel() }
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

    // Exact API's close mode may suppress lower-level exceptions. This is not
    // a proof of native socket closure or bounded OS DNS. Observable cleanup
    // failure or undrained cancellation permanently quarantines this process.
    private fun cleanup(a: Active, response: CloseableHttpResponse?, client: CloseableHttpClient?,
                        complete: Boolean, original: Throwable? = null) {
        val result = cleanupEvidence.finish(complete, original,
            { if (!complete || original != null) cancelExact(a) },
            { if (complete && original == null) response?.close()
              else response?.close(CloseMode.IMMEDIATE) },
            { client?.close(CloseMode.IMMEDIATE) },
            { disarm(a) })
        release(a, result.reusableAttempt)
        result.failure?.let { throw it }
    }

    @Suppress("DEPRECATION")
    override fun open(request: OriginalBoundedTransport.Request): OriginalBoundedTransport.Response {
        demand(!processUnconfirmed.get() && admitted(request) && current())
        // No binding with raw logging: SLF4J NOP must actually resolve.
        demand(LoggerFactory.getILoggerFactory() is NOPLoggerFactory)
        val uri = try { URI(request.url) } catch (_: java.net.URISyntaxException) { throw IOException("update URI refused") }
        demand(uri.scheme == "https" && uri.host != null && uri.userInfo == null &&
            uri.fragment == null && uri.port in listOf(-1, 443) && uri.toASCIIString() == request.url)
        val target = HttpHost("https", uri.host, 443)
        val get = HttpGet(uri).apply {
            version = HttpVersion.HTTP_1_1
            for ((name, value) in request.headers) setHeader(name, value)
            setHeader("Connection", "close")
        }
        val seconds = if (request.purpose == OriginalBoundedTransport.Purpose.APK ||
            request.purpose == OriginalBoundedTransport.Purpose.APK_CDN) 180L else 30L
        val a = Active(get, System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds))
        synchronized(lock) {
            demand(!stopped && !processUnconfirmed.get() && active == null)
            active = a
        }
        var client: CloseableHttpClient? = null
        var response: CloseableHttpResponse? = null
        try {
            try { a.timeout = timer.schedule({ expire(a) }, seconds, TimeUnit.SECONDS) }
            catch (t: Throwable) { cleanupEvidence.mark(); throw t }
            requireCurrent(a)
            val selector = ProxySelector.getDefault()
            val proxy = if (selector == null) Proxy.NO_PROXY else firstProxy(
                selector.select(uri) ?: throw IOException("update proxy unavailable"))
            requireCurrent(a)
            val proxyHost = if (proxy.type() == Proxy.Type.HTTP) {
                val address = proxy.address() as InetSocketAddress
                HttpHost("http", address.hostString, address.port)
            } else null

            val noReuse = ConnectionReuseStrategy { _, _, _ -> false }
            val config = http1Config()
            val originForm = uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: "")
            val executor = object : HttpRequestExecutor(config, noReuse, null) {
                override fun execute(r: ClassicHttpRequest, conn: HttpClientConnection,
                                     info: HttpResponseInformationCallback?, context: HttpContext): ClassicHttpResponse {
                    requireCurrent(a)
                    demand(!r.containsHeader("Authorization") && !r.containsHeader("Proxy-Authorization") &&
                        !r.containsHeader("Cookie"))
                    when (r.method) {
                        "CONNECT" -> demand(proxyHost != null && a.connectCrossed.compareAndSet(false, true) &&
                            r.requestUri == uri.host + ":443")
                        "GET" -> {
                            demand(a.getCrossed.compareAndSet(false, true) &&
                                (r.requestUri == originForm || r.requestUri == request.url))
                            val tls = conn.sslSession
                            demand(tls != null && tls.isValid && tls.protocol in setOf("TLSv1.2", "TLSv1.3"))
                            for ((name, value) in request.headers) {
                                val values = r.getHeaders(name)
                                demand(values.size == 1 && values[0].value == value)
                            }
                        }
                        else -> throw IOException("update method refused")
                    }
                    // Last exact owner gate before the library sends this single
                    // request. Revocation after the crossing cannot unsend it.
                    requireCurrent(a)
                    val reply = super.execute(r, conn, info, context)
                    if (r.method == "CONNECT" && reply.code != 200) {
                        cancelExact(a)
                        cleanupEvidence.effect { conn.close(CloseMode.IMMEDIATE) }
                        throw IOException("update tunnel refused")
                    }
                    return reply
                }
            }
            val dns = object : DnsResolver {
                override fun resolve(host: String): Array<InetAddress> {
                    requireCurrent(a)
                    val all = InetAddress.getAllByName(host)
                    requireCurrent(a)
                    return arrayOf(all.firstOrNull() ?: throw UnknownHostException("update DNS unavailable"))
                }
                override fun resolveCanonicalHostname(host: String): String = host
            }
            val manager = PoolingHttpClientConnectionManagerBuilder.create()
                .setConnectionFactory(ManagedHttpClientConnectionFactory.builder().http1Config(config).build())
                .setTlsSocketStrategy(ClientTlsStrategyBuilder.create()
                    .setHostVerificationPolicy(HostnameVerificationPolicy.BOTH)
                    .setHostnameVerifier(HttpsSupport.getDefaultHostnameVerifier())
                    .buildClassic())
                .setDnsResolver(dns)
                .setMaxConnTotal(1).setMaxConnPerRoute(1)
                .setDefaultSocketConfig(SocketConfig.custom().setSoTimeout(Timeout.ofSeconds(8)).build())
                .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(8)).build())
                .setDefaultTlsConfig(TlsConfig.custom().setHandshakeTimeout(Timeout.ofSeconds(8)).build())
                .build()
            try {
                val builder = HttpClients.custom()
                    .setConnectionManager(manager)
                    .setRequestExecutor(executor)
                    .setConnectionReuseStrategy(noReuse)
                    .disableAutomaticRetries().disableRedirectHandling()
                    .disableCookieManagement().disableContentCompression().disableAuthCaching()
                    .setDefaultCredentialsProvider(BasicCredentialsProvider())
                    .setDefaultRequestConfig(RequestConfig.custom()
                        .setAuthenticationEnabled(false)
                        .setHardCancellationEnabled(true)
                        .setConnectionRequestTimeout(Timeout.ofSeconds(8))
                        .setResponseTimeout(Timeout.ofSeconds(8))
                        .build())
                if (proxyHost != null) builder.setProxy(proxyHost)
                client = builder.build()
            } catch (t: Throwable) {
                try { cleanupEvidence.effect { manager.close(CloseMode.IMMEDIATE) } }
                catch (closing: Throwable) {
                    if (CleanupEvidence.rank(closing) > CleanupEvidence.rank(t)) throw closing
                }
                throw t
            }
            requireCurrent(a)
            val exactClient = client ?: throw IOException("update unavailable")
            val exactResponse = exactClient.execute(target, get, HttpClientContext.create())
            response = exactResponse
            requireCurrent(a)
            demand(a.getCrossed.get())
            val observedStatus = exactResponse.code
            val fields = exactResponse.headers
            demand(fields.size <= 128)
            val observedHeaders = fields.map { OriginalBoundedTransport.Header(it.name, it.value) }
            val entity = exactResponse.entity
            val stream = entity?.content ?: java.io.ByteArrayInputStream(byteArrayOf())
            val trailers = entity?.trailers
            return object : OriginalBoundedTransport.Response {
                private var eof = false
                private var closed = false
                override val status = observedStatus
                override val headers = observedHeaders
                override val body: InputStream = object : InputStream() {
                    private fun verifiedRead(read: () -> Int): Int {
                        demand(!closed)
                        requireCurrent(a)
                        val n = read()
                        requireCurrent(a)
                        if (n == -1) {
                            demand((entity?.isChunked != true || trailers != null) &&
                                (trailers?.get()?.isEmpty() ?: true))
                            requireCurrent(a)
                            eof = true
                        }
                        return n
                    }
                    override fun read(): Int = verifiedRead { stream.read() }
                    override fun read(b: ByteArray, off: Int, len: Int): Int =
                        verifiedRead { stream.read(b, off, len) }
                }
                override fun close() {
                    demand(!closed)
                    closed = true
                    cleanup(a, exactResponse, exactClient, eof)
                }
            }
        } catch (t: Throwable) {
            cleanup(a, response, client, false, t)
            throw t
        }
    }
}
