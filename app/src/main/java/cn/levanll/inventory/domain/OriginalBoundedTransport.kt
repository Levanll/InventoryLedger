package cn.levanll.inventory.domain

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * Inactive bounded protocol seam. NO actual HTTP implementation or app call
 * site. A later reviewed wire must enforce TLS/default verification, no auto
 * redirect, no ambient auth/cookies, identity content encoding, deadlines and
 * cancel/disconnect, and expose complete response headers before body reads.
 * No real network in these tests. No raw URL/header/body logging.
 */
internal class OriginalBoundedTransport(private val wire: Wire) {
    enum class Purpose { LATEST, DESCRIPTOR, DESCRIPTOR_CDN, APK, APK_CDN }
    data class Header(val name: String, val value: String)
    class Request internal constructor(val purpose: Purpose, val url: String) {
        val method: String = "GET"
        val headers: Map<String, String> = java.util.Collections.unmodifiableMap(linkedMapOf(
            "Accept" to if (purpose == Purpose.LATEST) "application/vnd.github+json" else "application/octet-stream",
            "Accept-Encoding" to "identity",
            "User-Agent" to "InventoryLedger (Android)"
        ))
    }
    interface Response : Closeable {
        val status: Int
        /** Complete header occurrences, not a map that drops duplicates. */
        val headers: List<Header>
        /** Transfer framing decoded, NOT content decompressed. */
        val body: InputStream
    }
    fun interface Wire { fun open(request: Request): Response }

    interface CheckOwner {
        /** Fresh B2 ticket/consent/reservation gate, once per exact boundary. */
        fun authorize(ticket: OriginalUpdateCheckSession.Ticket, boundary: OriginalUpdateCheckSession.RequestBoundary): Boolean
        fun current(ticket: OriginalUpdateCheckSession.Ticket): Boolean
    }
    interface DownloadOwner {
        /** Exact current C1 selection/receipt path, one request per boundary. */
        fun authorize(selection: OriginalInstallSession.Selection, purpose: Purpose): Boolean
        fun current(selection: OriginalInstallSession.Selection): Boolean
    }

    /** Stream evidence only, NOT actual private-file or archive/signature proof. */
    class StreamEvidence internal constructor(
        val selection: OriginalInstallSession.Selection,
        val fileToken: Any,
        val bytes: Long,
        val sha256: String
    )

    private class Rejected : RuntimeException()
    private data class Critical(val length: Long?, val location: String?)
    private data class Result(val status: Int, val location: String?, val bytes: Long)
    // Narrow ASCII header-name subset; unknown exotic names fail closed.
    private val namePattern = Regex("[!#$%&'*+.^_|~0-9A-Za-z-]{1,128}")
    private val lengthPattern = Regex("0|[1-9][0-9]{0,18}")
    private val versionPattern = Regex("""(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})""")
    private val hashPattern = Regex("[0-9a-f]{64}")
    private val base = "https://github.com/Levanll/InventoryLedger/releases/download/"

    private fun requireSafe(ok: Boolean) { if (!ok) throw Rejected() }

    /**
     * Only the fixed latest endpoint and Stage A-selected exact descriptor
     * URL are reachable here. Stage A owns metadata/descriptor hash/redirect
     * admission; the seam also independently bounds the actual streamed body.
     * Caller must finish/publish through B2, not treat null as proof of latest.
     */
    fun inspect(
        ticket: OriginalUpdateCheckSession.Ticket,
        owner: CheckOwner,
        installedPackage: String,
        installedVersion: String,
        installedCode: Int
    ): OriginalUpdateTrust.Candidate? = safe {
        val current = { owner.current(ticket) }
        requireSafe(installedPackage == OriginalUpdateTrust.PACKAGE && versionPattern.matches(installedVersion) &&
            installedCode in 1..2_100_000_000 && current())
        requireSafe(owner.authorize(ticket, OriginalUpdateCheckSession.RequestBoundary.LATEST))
        val latestBytes = ByteArrayOutputStream()
        fetch(Request(Purpose.LATEST, OriginalUpdateTrust.LATEST_URL),
            OriginalReleaseDecoder.MAX_BYTES.toLong(), null, false, current, latestBytes)
        val release = OriginalReleaseDecoder.decode(latestBytes.toByteArray()) ?: return@safe null
        val descriptor = release.assets.singleOrNull { it.name == OriginalUpdateTrust.DESCRIPTOR_NAME }
        val canonical = base + release.tag + "/" + OriginalUpdateTrust.DESCRIPTOR_NAME
        var first = false
        var redirect: String? = null
        var followed = false
        val result = OriginalUpdateTrust.inspect(installedPackage, installedVersion, installedCode, release) { url, cap ->
            requireSafe(current() && cap == OriginalUpdateTrust.MAX_DESCRIPTOR_BYTES)
            val asset = descriptor ?: throw Rejected()
            requireSafe(asset.bytes in 1L..cap.toLong())
            val purpose = if (!first) {
                requireSafe(url == canonical && url == asset.browserDownloadUrl)
                first = true
                requireSafe(owner.authorize(ticket, OriginalUpdateCheckSession.RequestBoundary.DESCRIPTOR))
                Purpose.DESCRIPTOR
            } else {
                requireSafe(!followed && redirect != null && url == redirect &&
                    OriginalUpdateTrust.admittedAssetRedirect(url))
                followed = true
                requireSafe(owner.authorize(ticket, OriginalUpdateCheckSession.RequestBoundary.DESCRIPTOR_CDN))
                Purpose.DESCRIPTOR_CDN
            }
            val sink = ByteArrayOutputStream()
            val reply = fetch(Request(purpose, url), cap.toLong(), asset.bytes,
                purpose == Purpose.DESCRIPTOR, current, sink)
            if (reply.status == 302) redirect = reply.location
            OriginalUpdateTrust.DescriptorResponse(reply.status, reply.location, sink.toByteArray())
        }
        requireSafe(current())
        result
    }

    /**
     * Only the exact selected Stage A candidate's canonical APK URL, plus one
     * admitted CDN hop. Caller owns the sink and must discard all partial or
     * unverified output on null/exception. No file creation, ownership or PM
     * verification here; evidence must be independently rehashed in D3/C1.
     */
    fun streamSelectedApk(
        selection: OriginalInstallSession.Selection,
        fileToken: Any,
        owner: DownloadOwner,
        sink: OutputStream
    ): StreamEvidence? = safe {
        val candidate = selection.completion.candidate
        val d = candidate.descriptor
        val url = base + "v${d.version}/${d.apkName}"
        requireSafe(versionPattern.matches(d.version) &&
            d.apkName == "InventoryLedger-${d.version}.apk" &&
            candidate.apkUrl == url && d.code in 1..2_100_000_000 &&
            d.sourceCommit.matches(Regex("[0-9a-f]{40}")) && d.sourceCommit != "0".repeat(40) &&
            d.bytes in 1L..OriginalUpdateTrust.MAX_APK_BYTES &&
            hashPattern.matches(d.sha256))
        val current = { owner.current(selection) }
        requireSafe(current() && owner.authorize(selection, Purpose.APK))
        val digest = MessageDigest.getInstance("SHA-256")
        val hashing = object : OutputStream() {
            override fun write(b: Int) { throw Rejected() }
            override fun write(b: ByteArray, off: Int, len: Int) {
                digest.update(b, off, len)
                sink.write(b, off, len)
            }
        }
        var response = fetch(Request(Purpose.APK, url), d.bytes, d.bytes, true, current, hashing)
        if (response.status == 302) {
            val location = response.location ?: throw Rejected()
            requireSafe(OriginalUpdateTrust.admittedAssetRedirect(location) &&
                current() && owner.authorize(selection, Purpose.APK_CDN))
            response = fetch(Request(Purpose.APK_CDN, location), d.bytes, d.bytes, false, current, hashing)
        }
        val observed = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        requireSafe(response.status == 200 && response.bytes == d.bytes && observed == d.sha256 && current())
        StreamEvidence(selection, fileToken, response.bytes, observed)
    }

    private fun critical(headers: List<Header>): Critical {
        val names = hashSetOf<String>()
        var length: Long? = null
        var location: String? = null
        var transfer = false
        val declared = headers.size
        requireSafe(declared in 0..128)
        val iterator = headers.iterator()
        var count = 0
        var chars = 0
        while (count < declared) {
            requireSafe(iterator.hasNext())
            val h = iterator.next()
            count++
            requireSafe(namePattern.matches(h.name) &&
                h.value.length <= 8192 && h.value.all { it == '\t' || it.code in 32..126 })
            chars += h.name.length + h.value.length
            requireSafe(chars <= 32768)
            when (val name = h.name.lowercase(Locale.ROOT)) {
                "content-length", "location", "content-encoding", "transfer-encoding", "content-type" -> {
                    requireSafe(names.add(name))
                    when (name) {
                        "content-length" -> {
                            requireSafe(lengthPattern.matches(h.value))
                            length = h.value.toLongOrNull() ?: throw Rejected()
                        }
                        "location" -> location = h.value
                        "content-encoding" -> requireSafe(h.value == "identity")
                        "transfer-encoding" -> { requireSafe(h.value == "chunked"); transfer = true }
                        else -> Unit
                    }
                }
            }
        }
        requireSafe(count == declared && !iterator.hasNext() && headers.size == declared &&
            !iterator.hasNext() && headers.size == declared)
        requireSafe(!transfer || length == null)
        return Critical(length, location)
    }

    private fun fetch(
        request: Request,
        cap: Long,
        expected: Long?,
        allowRedirect: Boolean,
        current: () -> Boolean,
        sink: OutputStream
    ): Result {
        requireSafe(cap in 1L..OriginalUpdateTrust.MAX_APK_BYTES && current())
        val result = closePreservingTerminal(wire.open(request)) { response ->
            requireSafe(current())
            val headers = critical(response.headers)
            when (response.status) {
                302 -> {
                    val location = headers.location ?: throw Rejected()
                    requireSafe(allowRedirect && OriginalUpdateTrust.admittedAssetRedirect(location) &&
                        (headers.length == null || headers.length == 0L))
                    // Strict first-hop redirect: no body and no bytes to the sink.
                    read(response.body, 0, 0, current, sink)
                    Result(302, location, 0)
                }
                200 -> {
                    requireSafe(headers.location == null)
                    val length = headers.length
                    val limit = expected ?: length ?: cap
                    requireSafe(limit in 1L..cap && (length == null ||
                        length in 1L..limit && (expected == null || length == expected)))
                    val count = read(response.body, limit, expected ?: length, current, sink)
                    Result(200, null, count)
                }
                else -> throw Rejected()
            }
        }
        // close/disconnect may reenter and revoke the owner.
        requireSafe(current())
        return result
    }

    private fun terminalPriority(error: Throwable): Int = when (error) {
        is Error -> 2
        is CancellationException -> 1
        else -> 0
    }

    /** Do not let ordinary protocol/IO rejection suppress close cancellation or fatal Error. */
    private inline fun <T> closePreservingTerminal(response: Response, block: (Response) -> T): T {
        var primary: Throwable? = null
        try {
            return block(response)
        } catch (error: Throwable) {
            primary = error
            throw error
        } finally {
            try {
                response.close()
            } catch (closing: Throwable) {
                val original = primary
                if (original == null) throw closing
                if (terminalPriority(closing) > terminalPriority(original)) {
                    if (closing !== original) closing.addSuppressed(original)
                    throw closing
                }
                if (original !== closing) original.addSuppressed(closing)
            }
        }
    }

    /** Read at most limit+1, test cap BEFORE sink write. No unbounded buffer. */
    private fun read(
        input: InputStream, limit: Long, exact: Long?, current: () -> Boolean, sink: OutputStream
    ): Long {
        val buffer = ByteArray(8192)
        var count = 0L
        while (true) {
            requireSafe(current())
            val requested = minOf(buffer.size.toLong(), limit - count + 1L).toInt()
            val got = input.read(buffer, 0, requested)
            if (got == -1) break
            requireSafe(got in 1..requested && got.toLong() <= limit - count && current())
            sink.write(buffer, 0, got)
            count += got
        }
        requireSafe((exact == null || count == exact) && current())
        return count
    }

    private inline fun <T> safe(block: () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Rejected) {
        null
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        // Malformed typed wire observation/stream failure, no raw details.
        null
    }
}
