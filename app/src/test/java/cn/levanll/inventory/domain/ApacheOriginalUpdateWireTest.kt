package cn.levanll.inventory.domain

import org.apache.hc.core5.http.MessageConstraintException
import org.apache.hc.core5.http.impl.io.ChunkedInputStream
import org.apache.hc.core5.http.impl.io.DefaultHttpResponseParser
import org.apache.hc.core5.http.impl.io.SessionInputBufferImpl
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy

class ApacheOriginalUpdateWireTest {
    private fun request(p: OriginalBoundedTransport.Purpose, url: String) =
        OriginalBoundedTransport.Request(p, url)

    @Test fun onlyExactOriginalUrlsAndSingletonDirectRouteAreAdmitted() {
        val latest = OriginalBoundedTransport.Purpose.LATEST
        val descriptor = OriginalBoundedTransport.Purpose.DESCRIPTOR
        val apk = OriginalBoundedTransport.Purpose.APK
        val base = "https://github.com/Levanll/InventoryLedger/releases/download/"
        assertTrue(ApacheOriginalUpdateWire.admitted(request(latest, OriginalUpdateTrust.LATEST_URL)))
        assertFalse(ApacheOriginalUpdateWire.admitted(request(latest, OriginalUpdateTrust.LATEST_URL + "?q=1")))
        assertTrue(ApacheOriginalUpdateWire.admitted(request(descriptor, base + "v1.4.5/inventoryledger-release.json")))
        assertFalse(ApacheOriginalUpdateWire.admitted(request(descriptor, base + "v01.4.5/inventoryledger-release.json")))
        assertFalse(ApacheOriginalUpdateWire.admitted(request(descriptor, base + "v1.4.5/next.json")))
        assertTrue(ApacheOriginalUpdateWire.admitted(request(apk, base + "v1.4.5/InventoryLedger-1.4.5.apk")))
        assertFalse(ApacheOriginalUpdateWire.admitted(request(apk, base + "v1.4.5/InventoryLedger-1.4.6.apk")))
        assertFalse(ApacheOriginalUpdateWire.admitted(request(apk, base + "v1.4.5/InventoryLedger-1.4.5.apk?x=1")))
        val http = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("synthetic.invalid", 8080))
        val socks = Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved("synthetic.invalid", 1080))
        assertSame(Proxy.NO_PROXY, ApacheOriginalUpdateWire.firstProxy(listOf(Proxy.NO_PROXY)))
        for (bad in listOf(emptyList(),listOf(http),listOf(socks),listOf(http,Proxy.NO_PROXY),
            listOf(Proxy.NO_PROXY,http),listOf(socks, Proxy.NO_PROXY), listOf(socks, http))) {
            try { ApacheOriginalUpdateWire.firstProxy(bad); fail("no fallback") }
            catch (_: IOException) { }
        }
    }

    private class Counting(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var observed = 0
        override fun read(): Int = super.read().also { if (it >= 0) observed++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) observed += it }
    }

    @Test fun actualCoreParserRejectsHugeChunkExtensionBeforeConsumingWholeBuffer() {
        val config = ApacheOriginalUpdateWire.http1Config()
        assertEquals(8192, config.maxLineLength)
        assertEquals(128, config.maxHeaderCount)
        assertEquals(8192, config.bufferSize)
        val source = Counting(("1;" + "z".repeat(65536) + "\r\na\r\n0\r\n\r\n")
            .toByteArray(Charsets.US_ASCII))
        val body = ChunkedInputStream(SessionInputBufferImpl(config.bufferSize, config.maxLineLength), source, config)
        try { body.read(); fail("unbounded chunk extension") }
        catch (_: MessageConstraintException) { }
        assertTrue(source.observed in 1..16384)
        // Do not close a failed chunk parser here: close may drain remaining bytes.
    }

    @Test fun actualCoreParserBoundsChunkSuffixAndExposesTrailers() {
        val config = ApacheOriginalUpdateWire.http1Config()
        val source = Counting(("1\r\na" + "z".repeat(65536) + "\r\n0\r\n\r\n")
            .toByteArray(Charsets.US_ASCII))
        val body = ChunkedInputStream(SessionInputBufferImpl(config.bufferSize, config.maxLineLength), source, config)
        assertEquals('a'.code, body.read())
        try { body.read(); fail("unbounded chunk suffix") }
        catch (_: MessageConstraintException) { }
        assertTrue(source.observed in 1..24576)
        val good = ChunkedInputStream(SessionInputBufferImpl(config.bufferSize, config.maxLineLength),
            ByteArrayInputStream("1\r\na\r\n0\r\nX-Foo: trailer\r\n\r\n".toByteArray(Charsets.US_ASCII)), config)
        assertEquals('a'.code, good.read())
        assertEquals(-1, good.read())
        assertEquals(1, good.footers.size)
        assertEquals("X-Foo", good.footers[0].name)
        good.close()
    }

    @Test fun actualCoreParserRetainsDuplicateHeaderOccurrencesAndBoundsLines() {
        val config = ApacheOriginalUpdateWire.http1Config()
        val parser = DefaultHttpResponseParser(config)
        val duplicate = parser.parse(SessionInputBufferImpl(config.bufferSize, config.maxLineLength),
            ByteArrayInputStream("HTTP/1.1 200 OK\r\nContent-Length: 1\r\nContent-Length: 1\r\n\r\n"
                .toByteArray(Charsets.US_ASCII)))
        assertEquals(2, duplicate.getHeaders("Content-Length").size)
        val source = Counting(("HTTP/1.1 200 OK\r\nX-Foo: " + "z".repeat(65536) + "\r\n\r\n")
            .toByteArray(Charsets.US_ASCII))
        try {
            DefaultHttpResponseParser(config).parse(
                SessionInputBufferImpl(config.bufferSize, config.maxLineLength), source)
            fail("unbounded header line")
        } catch (_: MessageConstraintException) { }
        assertTrue(source.observed in 1..16384)
    }


    private fun framed(input:ByteArray,fragmented:Boolean=false,check:(org.apache.hc.core5.http.ClassicHttpResponse)->Unit) {
        val source=if(fragmented) object:ByteArrayInputStream(input){
            override fun read(b:ByteArray,off:Int,len:Int)=super.read(b,off,minOf(len,1))
        } else ByteArrayInputStream(input)
        val output=java.io.ByteArrayOutputStream()
        // Unconnected dummy Socket, no network. These are the same Core
        // connection, factory, witness, request writer and entity reader
        // used by the platform TLS worker.
        java.net.Socket().use{socket->
            val conn=ApacheOriginalUpdateWire.FramedConnection()
            conn.bindOwnedStreams(socket,source,output)
            val get=org.apache.hc.core5.http.message.BasicClassicHttpRequest("GET","/fixture")
            get.version=org.apache.hc.core5.http.HttpVersion.HTTP_1_1
            get.setHeader("Host","fixture.invalid")
            get.setHeader("Connection","close")
            conn.sendRequestHeader(get)
            conn.flush()
            assertEquals("GET /fixture HTTP/1.1\r\nHost: fixture.invalid\r\nConnection: close\r\n\r\n",
                output.toString("US-ASCII"))
            check(conn.receiveFramed())
        }
    }
    private fun framedText(header:String,body:ByteArray=byteArrayOf(),fragmented:Boolean=false,
                           check:(org.apache.hc.core5.http.ClassicHttpResponse)->Unit) =
        framed(header.toByteArray(Charsets.US_ASCII)+body,fragmented,check)

    @Test fun actualFramedConnectionCompleteHeadersPreserveBinaryBodyAndEmptyRedirect(){
        val body=byteArrayOf(0,10,13,-1,32,9)
        for(fragmented in listOf(false,true)){
            framedText("HTTP/1.1 200 OK\r\nContent-Length: 6\r\nX-Note: one\r\nX-Note: two\r\n\r\n",
                body,fragmented){response->
                assertEquals(200,response.code)
                assertEquals(listOf("one","two"),response.getHeaders("X-Note").map{it.value})
                assertArrayEquals(body,response.entity.content.readBytes())
            }
            framedText("HTTP/1.1 302 Found\r\nContent-Length: 0\r\nLocation: https://fixture.invalid/\r\n\r\n",
                fragmented=fragmented){response->
                assertEquals(302,response.code)
                assertEquals(-1,response.entity.content.read())
            }
        }
    }

    @Test fun actualFramedConnectionRejectsIncompleteFoldedLfOnlyAndOutOfBoundsHeaders(){
        val status="HTTP/1.1 200 OK\r\nContent-Length: 1\r\n"
        val invalid=listOf(
            status, status+"\r", status+"X-Other: a",
            status+"X-Other: a\r\n folded\r\n\r\n",
            status+"X-Other: a\r\n\tfolded\r\n\r\n",
            "HTTP/1.1 200 OK\nContent-Length: 1\n\nx",
            status+"X-Other: a\rX\r\n\r\nx",
            "\r\n".repeat(5)+status+"\r\nx",
            status+"X-Other: "+"x".repeat(8193)+"\r\n\r\nx",
            status+(0 until 127).joinToString(""){"X-$it: a\r\n"}+"\r\nx",
            status+(0 until 9).joinToString(""){"X-$it: "+"x".repeat(8000)+"\r\n"}+"\r\nx",
            status+"Content-Length: 1\r\n\r\nx",
            status+"Transfer-Encoding: chunked\r\n\r\nx",
            status+"Content-Encoding: gzip\r\n\r\nx"
        )
        for((index,header) in invalid.withIndex()){
            for(fragmented in listOf(false,true)){
                try{
                    framedText(header,fragmented=fragmented){fail("unsafe response accepted: $index")}
                }catch(_:IOException){}catch(_:org.apache.hc.core5.http.HttpException){}
            }
        }
        framedText("\r\n".repeat(3)+status+
            (0 until 126).joinToString(""){"X-$it: a\r\n"}+"\r\nx"){response->
            assertEquals(127,response.headers.size)
            assertEquals('x'.code,response.entity.content.read())
            assertEquals(-1,response.entity.content.read())
        }
    }

    @Test fun closeAccountingDistinguishesOrdinaryRejectionFromStickyUncertainty() {
        var quarantines = 0
        val evidence = ApacheOriginalUpdateWire.CleanupEvidence { quarantines++ }
        val ordinary = IOException("synthetic protocol refusal")
        val rejected = evidence.finish(false, ordinary, {})
        assertSame(ordinary, rejected.failure)
        assertFalse(rejected.reusableAttempt)
        assertFalse(evidence.unconfirmed)
        assertEquals(0, quarantines)
        val fatal = AssertionError("synthetic fatal close")
        val cancel = java.util.concurrent.CancellationException("synthetic cancel close")
        val failed = evidence.finish(true, ordinary, { throw cancel }, { throw fatal })
        assertSame(fatal, failed.failure)
        assertFalse(failed.reusableAttempt)
        assertTrue(evidence.unconfirmed)
        assertEquals(2, quarantines)
        assertFalse(evidence.finish(true, null, {}).reusableAttempt)
    }

    @Test fun exactTimerAndOwnerCancellationAreOneShotAndUndrainedIsSticky() {
        val disarmed = ApacheOriginalUpdateWire.DrainLifecycle()
        disarmed.disarm()
        assertFalse(disarmed.beginTimer())
        assertFalse(disarmed.undrained())
        val active = ApacheOriginalUpdateWire.DrainLifecycle()
        assertTrue(active.beginTimer())
        assertTrue(active.beginCancel())
        assertFalse(active.beginCancel())
        active.disarm() // Future.cancel(false) cannot join a running callback.
        assertTrue(active.undrained())
        var quarantined = false
        val evidence = ApacheOriginalUpdateWire.CleanupEvidence { quarantined = true }
        if (active.undrained()) evidence.mark()
        assertTrue(quarantined)
        active.endCancel()
        assertTrue(active.undrained())
        active.endTimer()
        assertFalse(active.undrained())
        assertFalse(active.beginCancel())
        assertFalse(active.beginTimer())
        assertTrue(evidence.unconfirmed)
        assertFalse(evidence.finish(true, null, {}).reusableAttempt)
        val ownerCancel = ApacheOriginalUpdateWire.DrainLifecycle()
        assertTrue(ownerCancel.beginCancel())
        assertTrue(ownerCancel.undrained())
        ownerCancel.endCancel()
        ownerCancel.disarm()
        assertFalse(ownerCancel.undrained())
        assertFalse(ownerCancel.beginCancel())
    }

    // Real D1 protocol over fake responses using the same concrete wire's
    // close accounting. This is not real Apache network/close timing proof.
    private data class FakeReply(val code: Int, val bytes: ByteArray,
                                 val headers: List<OriginalBoundedTransport.Header>,
                                 val closeAction: () -> Unit = {})
    private class AccountingWire(private val replies: List<FakeReply>) : OriginalBoundedTransport.Wire {
        val requests = mutableListOf<OriginalBoundedTransport.Purpose>()
        val evidence = ApacheOriginalUpdateWire.CleanupEvidence()
        val eofAtClose = mutableListOf<Boolean>()
        private var ready = true
        override fun open(request: OriginalBoundedTransport.Request): OriginalBoundedTransport.Response {
            if (!ready) throw IOException("previous response not drained")
            ready = false
            requests += request.purpose
            val reply = replies[requests.lastIndex]
            return object : OriginalBoundedTransport.Response {
                private var eof = false
                private val input = ByteArrayInputStream(reply.bytes)
                override val status = reply.code
                override val headers = reply.headers
                override val body = object : java.io.InputStream() {
                    override fun read(): Int = input.read().also { if (it == -1) eof = true }
                    override fun read(b: ByteArray, off: Int, len: Int): Int =
                        input.read(b, off, len).also { if (it == -1) eof = true }
                }
                override fun close() {
                    eofAtClose += eof
                    val result = evidence.finish(eof, null, reply.closeAction)
                    ready = result.reusableAttempt
                    result.failure?.let { throw it }
                }
            }
        }
    }

    private val cdn = "https://release-assets.githubusercontent.com/github-production-release-asset-2e65be/123/12345678-1234-1234-1234-123456789abc?sig=fixture"
    private val apkBytes = "synthetic not APK".toByteArray()
    private fun hash(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private val releaseBase = "https://github.com/Levanll/InventoryLedger/releases/download/v1.4.5/"
    private val descriptorBytes = ("""{"schema":1,"package":"cn.levanll.inventory","version":"1.4.5","versionCode":11,"tag":"v1.4.5","sourceCommit":"${"12".repeat(20)}","apk":"InventoryLedger-1.4.5.apk","bytes":${apkBytes.size},"sha256":"${hash(apkBytes)}","signerSha256":"${OriginalUpdateTrust.SIGNER}"}""" + "\n").toByteArray()
    private fun asset(id: Int, name: String, bytes: ByteArray) =
        """{"id":$id,"name":"$name","state":"uploaded","size":${bytes.size},"digest":"sha256:${hash(bytes)}","browser_download_url":"$releaseBase$name"}"""
    private val latestBytes = """{"tag_name":"v1.4.5","draft":false,"prerelease":false,"assets":[${asset(1,"InventoryLedger-1.4.5.apk",apkBytes)},${asset(2,OriginalUpdateTrust.DESCRIPTOR_NAME,descriptorBytes)}]}""".toByteArray()
    private fun ok(bytes: ByteArray) = FakeReply(200, bytes,
        listOf(OriginalBoundedTransport.Header("Content-Length", bytes.size.toString())))
    private fun redirect(bytes: ByteArray = byteArrayOf(), closeAction: () -> Unit = {}) =
        FakeReply(302, bytes, listOf(OriginalBoundedTransport.Header("Location", cdn)), closeAction)

    private val prefs = mapOf(OriginalUpdateCheckPolicy.ENABLED to true,
        OriginalUpdateCheckPolicy.LAST_CHECK to 100L)
    private inner class CheckOwner : OriginalBoundedTransport.CheckOwner {
        val session = OriginalUpdateCheckSession()
        val ticket = (session.begin(mapOf(OriginalUpdateCheckPolicy.ENABLED to true),
            100, OriginalUpdateCheckPolicy.Trigger.MANUAL) as OriginalUpdateCheckSession.Start.Reserve).reservation.ticket
        var live = true
        init { assertTrue(session.acknowledge(ticket, true, prefs)) }
        override fun current(ticket: OriginalUpdateCheckSession.Ticket) = live && ticket === this.ticket
        override fun authorize(ticket: OriginalUpdateCheckSession.Ticket,
                               boundary: OriginalUpdateCheckSession.RequestBoundary) =
            current(ticket) && session.authorize(ticket, boundary, prefs)
    }

    @Test fun realD1RedirectReadsActualEofBeforeContinuation() {
        val owner = CheckOwner()
        val wire = AccountingWire(listOf(ok(latestBytes), redirect(), ok(descriptorBytes)))
        val candidate = OriginalBoundedTransport(wire).inspect(owner.ticket, owner,
            OriginalUpdateTrust.PACKAGE, "1.4.4", 10)
        assertNotNull(candidate)
        assertEquals(listOf(true, true, true), wire.eofAtClose)
        assertEquals(listOf(OriginalBoundedTransport.Purpose.LATEST,
            OriginalBoundedTransport.Purpose.DESCRIPTOR, OriginalBoundedTransport.Purpose.DESCRIPTOR_CDN),
            wire.requests)
        assertFalse(wire.evidence.unconfirmed)

        val completion = OriginalUpdateCheckSession.Completion.Verified(candidate!!)
        val selection = OriginalInstallSession().select(completion, completion, prefs)!!
        val downloadOwner = object : OriginalBoundedTransport.DownloadOwner {
            val purposes = mutableSetOf<OriginalBoundedTransport.Purpose>()
            override fun current(s: OriginalInstallSession.Selection) = s === selection
            override fun authorize(s: OriginalInstallSession.Selection,
                                   purpose: OriginalBoundedTransport.Purpose) = current(s) && purposes.add(purpose)
        }
        val download = AccountingWire(listOf(redirect(), ok(apkBytes)))
        val sink = java.io.ByteArrayOutputStream()
        assertNotNull(OriginalBoundedTransport(download).streamSelectedApk(selection, Any(), downloadOwner, sink))
        assertArrayEquals(apkBytes, sink.toByteArray())
        assertEquals(listOf(true, true), download.eofAtClose)
        assertEquals(listOf(OriginalBoundedTransport.Purpose.APK, OriginalBoundedTransport.Purpose.APK_CDN),
            download.requests)
    }

    @Test fun realD1UnreadFailedOrDetachedRedirectNeverContinues() {
        fun inspect(wire: AccountingWire, owner: CheckOwner) =
            OriginalBoundedTransport(wire).inspect(owner.ticket, owner, OriginalUpdateTrust.PACKAGE, "1.4.4", 10)
        val partial = AccountingWire(listOf(ok(latestBytes), redirect(byteArrayOf(1))))
        assertNull(inspect(partial, CheckOwner()))
        assertEquals(listOf(true, false), partial.eofAtClose)
        assertEquals(2, partial.requests.size)
        assertFalse(partial.evidence.unconfirmed) // ordinary protocol refusal
        val failed = AccountingWire(listOf(ok(latestBytes), redirect(closeAction = { throw IOException("synthetic close") })))
        assertNull(inspect(failed, CheckOwner()))
        assertEquals(2, failed.requests.size)
        assertTrue(failed.evidence.unconfirmed)
        val owner = CheckOwner()
        val stale = AccountingWire(listOf(ok(latestBytes), redirect(closeAction = { owner.live = false })))
        assertNull(inspect(stale, owner))
        assertEquals(2, stale.requests.size)
        val duplicate = AccountingWire(listOf(ok(latestBytes), redirect(), redirect()))
        assertNull(inspect(duplicate, CheckOwner()))
        assertEquals(listOf(true, true, false), duplicate.eofAtClose)
        assertEquals(3, duplicate.requests.size)
    }
}
