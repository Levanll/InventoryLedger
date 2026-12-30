package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class OriginalUpdateTrustTest {
    private val t = OriginalUpdateTrust
    private val apkHash = "ab".repeat(32)
    private val source = "12".repeat(20)
    private val cdn = "https://release-assets.githubusercontent.com/github-production-release-asset-2e65be/123/12345678-1234-1234-1234-123456789abc?sig=fixture"
    private val base = "https://github.com/Levanll/InventoryLedger/releases/download/v1.4.5/"

    private fun canonical() =
        """{"schema":1,"package":"cn.levanll.inventory","version":"1.4.5","versionCode":11,"tag":"v1.4.5","sourceCommit":"$source","apk":"InventoryLedger-1.4.5.apk","bytes":12345,"sha256":"$apkHash","signerSha256":"${t.SIGNER}"}""" + "\n"

    private fun digest(bytes: ByteArray): String = "sha256:" +
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun release(body: ByteArray = canonical().toByteArray()) = OriginalUpdateTrust.Release(
        "v1.4.5", draft = false, prerelease = false, assets = listOf(
            OriginalUpdateTrust.Asset(1, "InventoryLedger-1.4.5.apk", "uploaded", 12345, "sha256:$apkHash", base + "InventoryLedger-1.4.5.apk"),
            OriginalUpdateTrust.Asset(2, t.DESCRIPTOR_NAME, "uploaded", body.size.toLong(), digest(body), base + t.DESCRIPTOR_NAME)
        )
    )

    private class Fake(private val responses: List<OriginalUpdateTrust.DescriptorResponse>) : OriginalUpdateTrust.DescriptorTransport {
        val urls = mutableListOf<String>()
        override fun get(url: String, maxBytes: Int): OriginalUpdateTrust.DescriptorResponse {
            assertEquals(4096, maxBytes)
            urls += url
            assertTrue(urls.size <= responses.size)
            return responses[urls.lastIndex]
        }
    }

    private fun ok(body: ByteArray) = OriginalUpdateTrust.DescriptorResponse(200, null, body)
    private fun inspect(release: OriginalUpdateTrust.Release, fake: Fake, version: String = "1.4.4", code: Int = 10, pkg: String = t.PACKAGE) =
        t.inspect(pkg, version, code, release, fake)

    @Test fun canonicalDescriptorBindsBothAssetsAndNoRedirect() {
        val body = canonical().toByteArray()
        val fake = Fake(listOf(ok(body)))
        val result = inspect(release(body), fake)!!
        assertEquals("1.4.5", result.descriptor.version)
        assertEquals(11, result.descriptor.code)
        assertEquals(source, result.descriptor.sourceCommit)
        assertEquals(12345L, result.descriptor.bytes)
        assertEquals(apkHash, result.descriptor.sha256)
        assertEquals(base + "InventoryLedger-1.4.5.apk", result.apkUrl)
        assertEquals(listOf(base + t.DESCRIPTOR_NAME), fake.urls)
        assertEquals("https://api.github.com/repos/Levanll/InventoryLedger/releases/latest", t.LATEST_URL)
    }

    @Test fun assetCountAndSelectionUseTheSameDetachedSnapshot() {
        val r = release()
        val backing = r.assets.toMutableList()
        var firstSizeRead = true
        // Deterministic simulation: a third asset appears immediately after
        // the first size observation, before the list is copied. No threads
        // or real requests; the copied list must fail the exact-count gate.
        val changing = object : AbstractList<OriginalUpdateTrust.Asset>() {
            override val size: Int
                get() {
                    val observed = backing.size
                    if (firstSizeRead) {
                        firstSizeRead = false
                        backing.add(backing[0].copy(id = 3, name = "unrelated.txt"))
                    }
                    return observed
                }
            override fun get(index: Int) = backing[index]
        }
        val fake = Fake(emptyList())
        assertNull(inspect(r.copy(assets = changing), fake))
        assertFalse(firstSizeRead)
        assertEquals(3, backing.size)
        assertTrue(fake.urls.isEmpty())
    }

    @Test fun rejectMetadataBeforeAnyRequest() {
        val r = release()
        val a = r.assets.first()
        val d = r.assets.last()
        val bad = listOf(
            r.copy(draft = true), r.copy(prerelease = true),
            r.copy(tag = "next-v1.4.5"), r.copy(tag = "v01.4.5"),
            r.copy(tag = "v1.4.5\n"), r.copy(tag = "v1.4.4"),
            r.copy(assets = listOf(a)), r.copy(assets = listOf(a, d, a)),
            r.copy(assets = listOf(a, a)), r.copy(assets = listOf(a, d.copy(id = a.id))),
            r.copy(assets = listOf(a.copy(id = 0), d)),
            r.copy(assets = listOf(a.copy(name = "InventoryLedger-Next-1.4.5.apk"), d)),
            r.copy(assets = listOf(a.copy(state = "new"), d)),
            r.copy(assets = listOf(a.copy(bytes = 0), d)),
            r.copy(assets = listOf(a.copy(bytes = t.MAX_APK_BYTES + 1), d)),
            r.copy(assets = listOf(a.copy(digest = "sha256:" + "A".repeat(64)), d)),
            r.copy(assets = listOf(a.copy(browserDownloadUrl = a.browserDownloadUrl + "?x=1"), d)),
            r.copy(assets = listOf(a, d.copy(browserDownloadUrl = d.browserDownloadUrl.replace("github.com", "evil.invalid")))),
            r.copy(assets = listOf(a, d.copy(bytes = 4097)))
        )
        for (wrong in bad) {
            val fake = Fake(emptyList())
            assertNull(inspect(wrong, fake))
            assertTrue(fake.urls.isEmpty())
        }
        assertNull(inspect(r, Fake(emptyList()), pkg = "cn.levanll.inventory.next"))
        assertNull(inspect(r, Fake(emptyList()), version = "1.4.5"))
        assertNull(inspect(r, Fake(emptyList()), version = "1.4"))
        assertNull(inspect(r, Fake(emptyList()), code = 0))
    }

    @Test fun canonicalAndBindingRejectionsEvenWithMatchingDescriptorDigest() {
        val c = canonical()
        val bad = listOf(
            c.replace("\"schema\":1", "\"schema\":1,\"schema\":1"),
            c.replace("\"schema\":1", "\"schema\":2"),
            c.replace("\"schema\":1", "\"schema\":true"),
            c.replace("\"schema\":1", "\"schema\":01"),
            c.replace("\"schema\":1", "\"schema\": 1"),
            c.replace("\"schema\":1", "\"unknown\":0,\"schema\":1"),
            c.trimEnd(), c + "\n", "\uFEFF$c", c.replace("\n", "\r\n"),
            c.replace("cn.levanll.inventory", "cn.levanll.inventory.next"),
            c.replace("\"versionCode\":11", "\"versionCode\":10"),
            c.replace("\"versionCode\":11", "\"versionCode\":2147483647"),
            c.replace("\"versionCode\":11", "\"versionCode\":11.0"),
            c.replace("\"versionCode\":11", "\"versionCode\":011"),
            c.replace("\"versionCode\":11", "\"versionCode\":\"11\""),
            c.replace("\"versionCode\":11", "\"versionCode\":-11"),
            c.replace("\"tag\":\"v1.4.5\"", "\"tag\":\"v1.4.6\""),
            c.replace(source, "0".repeat(40)),
            c.replace(source, "Z".repeat(40)),
            c.replace("\"version\":\"1.4.5\"", "\"version\":\"01.4.5\""),
            c.replace("InventoryLedger-1.4.5.apk", "InventoryLedger-Next-1.4.5.apk"),
            c.replace("\"bytes\":12345", "\"bytes\":12346"),
            c.replace(apkHash, "cd".repeat(32)),
            c.replace(t.SIGNER, "de".repeat(32))
        )
        for (invalid in bad) {
            val body = invalid.toByteArray()
            val fake = Fake(listOf(ok(body)))
            assertNull(inspect(release(body), fake))
            assertEquals(1, fake.urls.size)
        }
    }

    @Test fun responseDigestLengthAndStatusMustMatch() {
        val body = canonical().toByteArray()
        val r = release(body)
        val changed = body.copyOf().also { it[0] = '['.code.toByte() }
        assertNull(inspect(r, Fake(listOf(ok(changed)))))
        assertNull(inspect(r, Fake(listOf(ok(body + byteArrayOf(0))))))
        assertNull(inspect(r, Fake(listOf(OriginalUpdateTrust.DescriptorResponse(206, null, body)))))
        assertNull(inspect(r, Fake(listOf(OriginalUpdateTrust.DescriptorResponse(200, cdn, body)))))
        assertNull(inspect(r, Fake(listOf(OriginalUpdateTrust.DescriptorResponse(302, cdn, body)))))
    }

    @Test fun oneDocumentedCdnRedirectOnly() {
        val body = canonical().toByteArray()
        val r = release(body)
        fun redirect(location: String?) = OriginalUpdateTrust.DescriptorResponse(302, location, byteArrayOf())
        val fake = Fake(listOf(redirect(cdn), ok(body)))
        assertNotNull(inspect(r, fake))
        assertEquals(listOf(base + t.DESCRIPTOR_NAME, cdn), fake.urls)
        val invalid = listOf(null, "//release-assets.githubusercontent.com/x",
            cdn.replace("https:", "http:"), cdn.replace("release-assets.githubusercontent.com", "release-assets.githubusercontent.com.evil.invalid"),
            cdn.replace("release-assets.githubusercontent.com", "evil.invalid@release-assets.githubusercontent.com"),
            cdn.replace("release-assets.githubusercontent.com", "release-assets.githubusercontent.com:443"),
            cdn.replace("release-assets.githubusercontent.com", "release-assets.githubusercontent.com."),
            cdn.replace("/123/", "/../"), cdn.replace("/123/", "/%2e%2e/"),
            cdn.substringBefore("?"), cdn + "#fragment", cdn + "\n",
            cdn.replace("?sig", "\\?sig"), "https://127.0.0.1/x?sig=fixture")
        for (url in invalid) {
            val one = Fake(listOf(redirect(url)))
            assertNull(inspect(r, one))
            assertEquals(1, one.urls.size)
        }
        val twice = Fake(listOf(redirect(cdn), redirect(cdn)))
        assertNull(inspect(r, twice))
        assertEquals(2, twice.urls.size)
    }

    @Test fun transportFailurePropagatesAndDoesNotFallback() {
        var calls = 0
        val failure = java.io.IOException("synthetic")
        try {
            t.inspect(t.PACKAGE, "1.4.4", 10, release()) { _, _ ->
                calls++
                throw failure
            }
            fail("must propagate")
        } catch (observed: java.io.IOException) {
            assertSame(failure, observed)
        }
        assertEquals(1, calls)
    }
}
