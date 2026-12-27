package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class OriginalBoundedTransportTest {
    private val t = OriginalUpdateTrust
    private val p = OriginalUpdateCheckPolicy
    private val fresh = mapOf(p.ENABLED to true, p.LAST_CHECK to 100L)
    private val base = "https://github.com/Levanll/InventoryLedger/releases/download/v1.4.5/"
    private val apk = "Synthetic bytes; NOT an APK".toByteArray()
    private val cdn = "https://release-assets.githubusercontent.com/github-production-release-asset-2e65be/123/12345678-1234-1234-1234-123456789abc?sig=fixture"
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private val descriptor = ("""{"schema":1,"package":"cn.levanll.inventory","version":"1.4.5","versionCode":11,"tag":"v1.4.5","sourceCommit":"${"12".repeat(20)}","apk":"InventoryLedger-1.4.5.apk","bytes":${apk.size},"sha256":"${hash(apk)}","signerSha256":"${t.SIGNER}"}""" + "\n").toByteArray()
    private fun asset(id: Int, name: String, bytes: ByteArray) =
        """{"id":$id,"name":"$name","state":"uploaded","size":${bytes.size},"digest":"sha256:${hash(bytes)}","browser_download_url":"$base$name"}"""
    private val latest = """{"tag_name":"v1.4.5","draft":false,"prerelease":false,"assets":[${asset(1,"InventoryLedger-1.4.5.apk",apk)},${asset(2,t.DESCRIPTOR_NAME,descriptor)}]}""".toByteArray()
    private fun header(name: String, value: String) = OriginalBoundedTransport.Header(name, value)

    private class Body(bytes: ByteArray, val afterRead: (() -> Unit)? = null) : InputStream() {
        private val inner = ByteArrayInputStream(bytes)
        var readCount = 0
        override fun read(): Int = error("unexpected unbounded read route")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = inner.read(b, off, len)
            if (count > 0) { readCount += count; afterRead?.invoke() }
            return count
        }
    }
    private class Reply(
        override val status: Int,
        override val headers: List<OriginalBoundedTransport.Header>,
        override val body: InputStream,
        private val closeEffect: (() -> Unit)? = null
    ) : OriginalBoundedTransport.Response {
        var closed = false
        override fun close() { closed = true; body.close(); closeEffect?.invoke() }
    }
    private fun reply(bytes: ByteArray, headers: List<OriginalBoundedTransport.Header> = emptyList()) =
        Reply(200, headers, Body(bytes))
    private fun redirect(url: String = cdn, bytes: ByteArray = byteArrayOf()) =
        Reply(302, listOf(header("Location", url)), Body(bytes))
    private class Fake(private val replies: List<Reply>) : OriginalBoundedTransport.Wire {
        val requests = mutableListOf<OriginalBoundedTransport.Request>()
        override fun open(request: OriginalBoundedTransport.Request): OriginalBoundedTransport.Response {
            requests += request
            assertTrue("unexpected request", requests.size <= replies.size)
            return replies[requests.lastIndex]
        }
    }

    private inner class Check : OriginalBoundedTransport.CheckOwner {
        val session = OriginalUpdateCheckSession()
        val ticket = (session.begin(mapOf(p.ENABLED to true), 100L, OriginalUpdateCheckPolicy.Trigger.MANUAL)
            as OriginalUpdateCheckSession.Start.Reserve).reservation.ticket
        var live = true
        val boundaries = mutableListOf<OriginalUpdateCheckSession.RequestBoundary>()
        init { assertTrue(session.acknowledge(ticket, true, fresh)) }
        override fun current(ticket: OriginalUpdateCheckSession.Ticket) = live && ticket === this.ticket
        override fun authorize(ticket: OriginalUpdateCheckSession.Ticket, boundary: OriginalUpdateCheckSession.RequestBoundary): Boolean {
            if (!current(ticket) || !session.authorize(ticket, boundary, fresh)) return false
            boundaries += boundary
            return true
        }
        fun revoke() { live = false; session.cancel(ticket) }
    }
    private fun inspect(fake: Fake, owner: Check = Check(), pkg: String = t.PACKAGE) =
        OriginalBoundedTransport(fake).inspect(owner.ticket, owner, pkg, "1.4.4", 10)

    private fun candidate() = OriginalUpdateTrust.Candidate(
        OriginalUpdateTrust.Descriptor("1.4.5", 11, "12".repeat(20), "InventoryLedger-1.4.5.apk",
            apk.size.toLong(), hash(apk)), base + "InventoryLedger-1.4.5.apk"
    )
    private inner class Download : OriginalBoundedTransport.DownloadOwner {
        val session = OriginalInstallSession()
        val completion = OriginalUpdateCheckSession.Completion.Verified(candidate())
        val selection = session.select(completion, completion, fresh)!!
        val purposes = mutableListOf<OriginalBoundedTransport.Purpose>()
        var live = true
        override fun current(selection: OriginalInstallSession.Selection) = live && selection === this.selection
        override fun authorize(selection: OriginalInstallSession.Selection, purpose: OriginalBoundedTransport.Purpose): Boolean {
            if (!current(selection) || purpose in purposes) return false
            purposes += purpose
            return true
        }
    }

    @Test fun exactMetadataAndDescriptorUseFixedGetNoAmbientHeaders() {
        val a = reply(latest, listOf(header("Content-Length", latest.size.toString())))
        val b = reply(descriptor, listOf(header("Content-Encoding", "identity")))
        val fake = Fake(listOf(a,b))
        val owner = Check()
        assertEquals(candidate(), inspect(fake, owner))
        assertEquals(listOf(t.LATEST_URL, base + t.DESCRIPTOR_NAME), fake.requests.map { it.url })
        for (request in fake.requests) {
            assertEquals("GET", request.method)
            assertEquals(setOf("Accept", "Accept-Encoding", "User-Agent"), request.headers.keys)
            assertEquals("identity", request.headers["Accept-Encoding"])
        }
        assertTrue(a.closed && b.closed)
        assertEquals(OriginalUpdateCheckSession.Completion.Verified(candidate()),
            owner.session.finish(owner.ticket, candidate(), fresh))
    }

    @Test fun descriptorOneExactCdnHopOnlyAndLatestNeverRedirects() {
        val a = reply(latest); val b = redirect(); val c = reply(descriptor)
        val fake = Fake(listOf(a,b,c))
        assertEquals(candidate(), inspect(fake))
        assertEquals(listOf(t.LATEST_URL, base+t.DESCRIPTOR_NAME, cdn), fake.requests.map { it.url })
        assertTrue(listOf(a,b,c).all { it.closed })
        for (bad in listOf(redirect("https://evil.invalid/asset"), redirect(bytes = byteArrayOf(1)))) {
            val first = reply(latest)
            val wire = Fake(listOf(first,bad))
            assertNull(inspect(wire)); assertEquals(2,wire.requests.size); assertTrue(bad.closed)
        }
        val twice = Fake(listOf(reply(latest),redirect(),redirect()))
        assertNull(inspect(twice)); assertEquals(3,twice.requests.size)
        val latestRedirect = redirect()
        val wrong = Fake(listOf(latestRedirect))
        assertNull(inspect(wrong)); assertEquals(1,wrong.requests.size); assertTrue(latestRedirect.closed)
    }

    @Test fun malformedCriticalHeadersRejectBeforeBodyAndClose() {
        val invalid = listOf(
            listOf(header("Content-Length","1"),header("content-length","1")),
            listOf(header("Content-Length","01")), listOf(header("Content-Length","9223372036854775808")),
            listOf(header("Content-Length","0")), listOf(header("Content-Encoding","gzip")),
            listOf(header("Content-Encoding","identity"),header("content-encoding","identity")),
            listOf(header("Transfer-Encoding","chunked"),header("Content-Length",latest.size.toString())),
            listOf(header("Transfer-Encoding","gzip")), listOf(header("Location",cdn)),
            listOf(header("Bad Name","x")), listOf(header("X-Test","x\r\ny")),
            listOf(header("X-Test","x".repeat(8193))),
            List(129) { header("X-Test","x") }
        )
        for (headers in invalid) {
            val r = reply(latest,headers); val fake=Fake(listOf(r))
            assertNull(inspect(fake)); assertTrue(r.closed)
            assertEquals(0,(r.body as Body).readCount)
        }
        val duplicate = Reply(302,listOf(header("Location",cdn),header("location",cdn)),Body(byteArrayOf()))
        val fake=Fake(listOf(reply(latest),duplicate))
        assertNull(inspect(fake)); assertTrue(duplicate.closed); assertEquals(0,(duplicate.body as Body).readCount)
    }

    @Test fun declaredHeaderCardinalityAndIteratorMustAgreeWithoutHidingDuplicates() {
        val one = listOf(header("Content-Length",latest.size.toString()))
        val short = object : List<OriginalBoundedTransport.Header> by one { override val size = 2 }
        val long = object : List<OriginalBoundedTransport.Header> by one { override val size = 0 }
        val backing = one.toMutableList()
        var firstSizeRead = true
        val growing = object : AbstractList<OriginalBoundedTransport.Header>() {
            override val size: Int
                get() {
                    val observed = backing.size
                    if (firstSizeRead) {
                        firstSizeRead = false
                        backing.add(header("content-length",latest.size.toString()))
                    }
                    return observed
                }
            override fun get(index: Int) = backing[index]
        }
        val throwing = object : List<OriginalBoundedTransport.Header> by one {
            override fun iterator(): Iterator<OriginalBoundedTransport.Header> =
                throw IllegalStateException("synthetic malformed iterator")
        }
        for (headers in listOf(short,long,growing,throwing)) {
            val r=reply(latest,headers)
            val fake=Fake(listOf(r))
            assertNull(inspect(fake)); assertTrue(r.closed)
            assertEquals(0,(r.body as Body).readCount)
            assertEquals(1,fake.requests.size)
        }
        assertEquals(2,backing.size)
    }

    @Test fun latestAndDescriptorReadAtMostCapPlusOneAndNoLengthCoercion() {
        val cap = OriginalReleaseDecoder.MAX_BYTES
        val r = reply(ByteArray(cap+50)); val fake=Fake(listOf(r))
        assertNull(inspect(fake)); assertEquals(cap+1,(r.body as Body).readCount); assertTrue(r.closed)
        val declaredSmall = reply(latest,listOf(header("Content-Length","3")))
        assertNull(inspect(Fake(listOf(declaredSmall))))
        assertEquals(4,(declaredSmall.body as Body).readCount); assertTrue(declaredSmall.closed)
        val extra = reply(descriptor+byteArrayOf(1,2,3)); val w=Fake(listOf(reply(latest),extra))
        assertNull(inspect(w)); assertEquals(descriptor.size+1,(extra.body as Body).readCount); assertTrue(extra.closed)
        val short=reply(descriptor.copyOf(descriptor.size-1)); val q=Fake(listOf(reply(latest),short))
        assertNull(inspect(q)); assertTrue(short.closed)
        val wrongLength=reply(descriptor,listOf(header("Content-Length",(descriptor.size+1).toString())))
        assertNull(inspect(Fake(listOf(reply(latest),wrongLength)))); assertEquals(0,(wrongLength.body as Body).readCount)
        val zero=Reply(200,emptyList(),object:InputStream() {
            override fun read()=-1
            override fun read(b:ByteArray,off:Int,len:Int)=0
        })
        assertNull(inspect(Fake(listOf(zero)))); assertTrue(zero.closed)
    }

    @Test fun ownerRevocationAndInvalidInstalledIdentityCannotDispatchFurther() {
        val no=Fake(emptyList())
        assertNull(inspect(no,pkg=t.PACKAGE+".next")); assertTrue(no.requests.isEmpty())
        val stale=Check(); stale.revoke()
        assertNull(inspect(no,stale)); assertTrue(no.requests.isEmpty())
        val owner=Check()
        val r=Reply(200,emptyList(),Body(latest) { owner.revoke() })
        val fake=Fake(listOf(r))
        assertNull(inspect(fake,owner)); assertEquals(1,fake.requests.size); assertTrue(r.closed)
        assertEquals(OriginalUpdateCheckSession.Completion.Detached,owner.session.finish(owner.ticket,candidate(),fresh))
    }

    @Test fun cancellationPropagatesAndReadFailureClosesWithoutFallback() {
        val cancelled=Reply(200,emptyList(),object:InputStream() {
            override fun read():Int=throw CancellationException("synthetic")
            override fun read(b:ByteArray,off:Int,len:Int):Int=throw CancellationException("synthetic")
        })
        try { inspect(Fake(listOf(cancelled))); fail("cancellation swallowed") }
        catch (_:CancellationException) { }
        assertTrue(cancelled.closed)
        val failed=Reply(200,emptyList(),object:InputStream() {
            override fun read():Int=throw IOException("synthetic")
            override fun read(b:ByteArray,off:Int,len:Int):Int=throw IOException("synthetic")
        })
        assertNull(inspect(Fake(listOf(failed)))); assertTrue(failed.closed)
    }

    @Test fun terminalCloseCancellationOrErrorOutranksOrdinaryRejectionAndIo() {
        val closingCancelled=CancellationException("synthetic close")
        val rejected=Reply(200,listOf(header("Content-Encoding","gzip")),Body(latest)) { throw closingCancelled }
        try { inspect(Fake(listOf(rejected))); fail("close cancellation swallowed") }
        catch (e:CancellationException) { assertSame(closingCancelled,e); assertEquals(1,e.suppressed.size) }
        assertTrue(rejected.closed); assertEquals(0,(rejected.body as Body).readCount)

        val closingError=AssertionError("synthetic close fatal")
        val io=IOException("synthetic body IO")
        val broken=Reply(200,emptyList(),object:InputStream() {
            override fun read():Int=throw io
            override fun read(b:ByteArray,off:Int,len:Int):Int=throw io
        }) { throw closingError }
        try { inspect(Fake(listOf(broken))); fail("close fatal swallowed") }
        catch (e:AssertionError) { assertSame(closingError,e); assertSame(io,e.suppressed.single()) }
        assertTrue(broken.closed)

        val primary=CancellationException("synthetic body cancellation")
        val closeIo=IOException("synthetic close IO")
        val cancelled=Reply(200,emptyList(),object:InputStream() {
            override fun read():Int=throw primary
            override fun read(b:ByteArray,off:Int,len:Int):Int=throw primary
        }) { throw closeIo }
        try { inspect(Fake(listOf(cancelled))); fail("body cancellation swallowed") }
        catch (e:CancellationException) { assertSame(primary,e); assertSame(closeIo,e.suppressed.single()) }
        assertTrue(cancelled.closed)

        val fatal=AssertionError("synthetic body fatal")
        val closeCancelled=CancellationException("synthetic close cancellation")
        val failed=Reply(200,emptyList(),object:InputStream() {
            override fun read():Int=throw fatal
            override fun read(b:ByteArray,off:Int,len:Int):Int=throw fatal
        }) { throw closeCancelled }
        try { inspect(Fake(listOf(failed))); fail("body fatal swallowed") }
        catch (e:AssertionError) { assertSame(fatal,e); assertSame(closeCancelled,e.suppressed.single()) }
        assertTrue(failed.closed)
    }

    @Test fun postCloseRevocationCannotDispatchOrReturnStreamEvidence() {
        val check=Check()
        val r=Reply(200,emptyList(),Body(latest)) { check.revoke() }
        val w=Fake(listOf(r))
        assertNull(inspect(w,check)); assertTrue(r.closed); assertEquals(1,w.requests.size)

        val download=Download()
        val a=Reply(200,emptyList(),Body(apk)) { download.live=false }
        val sink=ByteArrayOutputStream()
        assertNull(OriginalBoundedTransport(Fake(listOf(a))).streamSelectedApk(download.selection,Any(),download,sink))
        assertTrue(a.closed)
        assertArrayEquals(apk,sink.toByteArray()) // caller must discard unverified bytes
    }

    @Test fun apkExactHashAndReceiptTokenBoundToCurrentSelectionAndOneHop() {
        val owner=Download()
        val token=Any()
        val sink=ByteArrayOutputStream()
        val a=redirect(); val b=reply(apk,listOf(header("Content-Length",apk.size.toString())))
        val fake=Fake(listOf(a,b))
        val evidence=OriginalBoundedTransport(fake).streamSelectedApk(owner.selection,token,owner,sink)!!
        assertSame(token,evidence.fileToken); assertSame(owner.selection,evidence.selection)
        assertEquals(apk.size.toLong(),evidence.bytes); assertEquals(hash(apk),evidence.sha256)
        assertArrayEquals(apk,sink.toByteArray())
        assertEquals(listOf(base+"InventoryLedger-1.4.5.apk",cdn),fake.requests.map { it.url })
        assertTrue(a.closed && b.closed)
        assertNull(OriginalBoundedTransport(fake).streamSelectedApk(owner.selection,token,owner,ByteArrayOutputStream()))
        assertEquals(2,fake.requests.size)
    }

    @Test fun apkShortExtraDigestFailureRedirectAndSinkErrorProduceNoEvidence() {
        for (body in listOf(apk.copyOf(apk.size-1),apk+byteArrayOf(1,2),ByteArray(apk.size))) {
            val owner=Download(); val sink=ByteArrayOutputStream(); val r=reply(body)
            assertNull(OriginalBoundedTransport(Fake(listOf(r))).streamSelectedApk(owner.selection,Any(),owner,sink))
            assertTrue(sink.size()<=apk.size); assertTrue(r.closed)
            assertTrue((r.body as Body).readCount<=apk.size+1)
        }
        val owner=Download()
        val two=Fake(listOf(redirect(),redirect()))
        assertNull(OriginalBoundedTransport(two).streamSelectedApk(owner.selection,Any(),owner,ByteArrayOutputStream()))
        assertEquals(2,two.requests.size)
        val current=Download()
        val sink=object:OutputStream() {
            override fun write(b:Int) { throw IOException("synthetic sink") }
            override fun write(b:ByteArray,off:Int,len:Int) { throw IOException("synthetic sink") }
        }
        val r=reply(apk)
        assertNull(OriginalBoundedTransport(Fake(listOf(r))).streamSelectedApk(current.selection,Any(),current,sink))
        assertTrue(r.closed)
    }

    @Test fun staleDownloadOwnerCannotEmitEvidenceOrDispatch() {
        val owner=Download(); val other=Download(); val fake=Fake(emptyList())
        assertNull(OriginalBoundedTransport(fake).streamSelectedApk(other.selection,Any(),owner,ByteArrayOutputStream()))
        assertTrue(fake.requests.isEmpty())
        val sink=ByteArrayOutputStream()
        val r=Reply(200,emptyList(),Body(apk) { owner.live=false })
        val wire=Fake(listOf(r))
        assertNull(OriginalBoundedTransport(wire).streamSelectedApk(owner.selection,Any(),owner,sink))
        assertEquals(0,sink.size()); assertTrue(r.closed)
    }
}
