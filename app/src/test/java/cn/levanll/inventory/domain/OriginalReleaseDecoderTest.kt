package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class OriginalReleaseDecoderTest {
    private val t = OriginalUpdateTrust
    private val decoder = OriginalReleaseDecoder
    private val base = "https://github.com/Levanll/InventoryLedger/releases/download/v1.4.5/"
    private fun asset(id: String, name: String, size: String, digest: String = "sha256:" + "ab".repeat(32)) =
        """{"id":$id,"name":"$name","state":"uploaded","size":$size,"digest":"$digest","browser_download_url":"$base$name","uploader":{"login":"fixture","ignored":[true,null,-1.25e+2]}}"""
    private fun json(first: String = asset("1", "InventoryLedger-1.4.5.apk", "12345"),
                     second: String = asset("2", t.DESCRIPTOR_NAME, "256")) =
        """{"tag_name":"v1.4.5","draft":false,"prerelease":false,"assets":[$first,$second],"body":"local fixture"}"""
    private fun decode(s: String) = decoder.decode(s.toByteArray(Charsets.UTF_8))

    @Test fun exactTypedMetadataAndUnknownFieldsDoNotChangeAssetSelection() {
        val release = decode(" \r\n" + json() + "\t")!!
        assertEquals("v1.4.5", release.tag)
        assertFalse(release.draft); assertFalse(release.prerelease)
        assertEquals(2, release.assets.size)
        assertEquals(1L, release.assets[0].id)
        assertEquals(12345L, release.assets[0].bytes)
        assertEquals(base + t.DESCRIPTOR_NAME, release.assets[1].browserDownloadUrl)
        assertEquals("sha256:" + "ab".repeat(32), release.assets[0].digest)
        try {
            (release.assets as MutableList<OriginalUpdateTrust.Asset>).clear()
            fail("mutable asset list")
        } catch (_: UnsupportedOperationException) { }
        assertEquals(2, release.assets.size)
        assertNotNull(decode(json().replace("local fixture", """Unicode \uD83D\uDE00 and \"quoted\" / 中文""")))
    }

    @Test fun duplicateDecodedKeysAtEveryDepthAreRejected() {
        val body = json()
        val bad = listOf(
            body.replace("\"draft\":false", "\"draft\":false,\"draft\":false"),
            body.replace("\"draft\":false", """ "draft":false,"dr\u0061ft":false """),
            body.replace("\"id\":1", "\"id\":1,\"id\":1"),
            body.replace("\"login\":\"fixture\"", "\"login\":\"fixture\",\"login\":\"other\""),
            body.replace("\"body\":\"local fixture\"", "\"body\":\"local fixture\",\"body\":null")
        )
        for (candidate in bad) assertNull(decode(candidate))
    }

    @Test fun requiredCriticalTypesAndCompleteTwoAssetsCannotBeCoerced() {
        val body = json()
        val bad = listOf(
            body.replace("\"tag_name\":\"v1.4.5\"", "\"tag_name\":null"),
            body.replace("\"draft\":false", "\"draft\":\"false\""),
            body.replace("\"prerelease\":false", "\"prerelease\":0"),
            body.replace("\"draft\":false,", ""),
            json(asset("0", "InventoryLedger-1.4.5.apk", "12345")),
            json(asset("-1", "InventoryLedger-1.4.5.apk", "12345")),
            json(asset("1.0", "InventoryLedger-1.4.5.apk", "12345")),
            json(asset("1e0", "InventoryLedger-1.4.5.apk", "12345")),
            json(asset("\"1\"", "InventoryLedger-1.4.5.apk", "12345")),
            json(asset("9223372036854775808", "InventoryLedger-1.4.5.apk", "12345")),
            json(asset("1", "InventoryLedger-1.4.5.apk", "0")),
            json(asset("1", "InventoryLedger-1.4.5.apk", "1.0")),
            body.replace("\"digest\":\"sha256:" + "ab".repeat(32) + "\"", "\"digest\":null"),
            body.replace("\"state\":\"uploaded\"", "\"state\":true"),
            body.replace("\"name\":\"InventoryLedger-1.4.5.apk\"", "\"name\":[]"),
            body.replace("\"browser_download_url\":\"$base${t.DESCRIPTOR_NAME}\"", "\"browser_download_url\":null"),
            body.replace("],\"body\"", "," + asset("3", "extra", "1") + "],\"body\""),
            body.replace("," + asset("2", t.DESCRIPTOR_NAME, "256"), ""),
            body.replace("\"assets\":[", "\"assets\":{")
        )
        for (candidate in bad) assertNull(decode(candidate))
        assertEquals(Long.MAX_VALUE, decode(json(asset(Long.MAX_VALUE.toString(), "InventoryLedger-1.4.5.apk", "1")))!!.assets[0].id)
    }

    @Test fun invalidJsonUtf8EscapesAndTrailingContentFailClosed() {
        val body = json()
        for (candidate in listOf(
            body.dropLast(1), body + "{}", "\uFEFF" + body, body + "x",
            body.replace("local fixture", """\q"""),
            body.replace("local fixture", """\uD800"""),
            body.replace("local fixture", """\uDC00"""),
            body.replace("local fixture", """\uD800\u0041"""),
            body.replace("local fixture", "line\nfeed"),
            body.replace("\"body\":", "/*comment*/\"body\":"),
            body.replace("local fixture", """\u000g"""),
            body.replace("\"id\":1", "\"id\":01"),
            body.replace("-1.25e+2", "1e+"),
            body.replace("-1.25e+2", "1."),
            body.replace("\"body\":\"local fixture\"", "\"body\":\"fixture\",")
        )) assertNull(decode(candidate))
        assertNull(decoder.decode(byteArrayOf(0xC0.toByte(), 0xAF.toByte())))
        assertNull(decoder.decode(body.toByteArray() + byteArrayOf(0x80.toByte())))
        assertNull(decoder.decode(byteArrayOf()))
    }

    @Test fun strictResourceCapsRejectWithoutPartialRelease() {
        val body = json()
        val exact = body + " ".repeat(decoder.MAX_BYTES - body.toByteArray().size)
        assertNotNull(decode(exact))
        assertNull(decode(exact + " "))
        assertNotNull(decode(body.replace("local fixture", "x".repeat(65_536))))
        assertNull(decode(body.replace("local fixture", "x".repeat(65_537))))
        assertNull(decode(body.replace("\"body\"", "\"" + "k".repeat(257) + "\"")))
        assertNull(decode(body.replace("\"local fixture\"", "[".repeat(25) + "null" + "]".repeat(25))))
        assertNull(decode(body.replace("\"local fixture\"", "[" + List(8193) { "0" }.joinToString(",") + "]")))
        assertNull(decode(body.replace("-1.25e+2", "1".repeat(129))))
    }

    @Test fun validDecodedMetadataStillRequiresExactHashedDescriptorInStageA() {
        val descriptor = ("""{"schema":1,"package":"cn.levanll.inventory","version":"1.4.5","versionCode":11,"tag":"v1.4.5","sourceCommit":"${"12".repeat(20)}","apk":"InventoryLedger-1.4.5.apk","bytes":12345,"sha256":"${"ab".repeat(32)}","signerSha256":"${t.SIGNER}"}""" + "\n").toByteArray(Charsets.US_ASCII)
        val digest = "sha256:" + java.security.MessageDigest.getInstance("SHA-256").digest(descriptor)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val release = decode(json(second = asset("2", t.DESCRIPTOR_NAME, descriptor.size.toString(), digest)))!!
        var requests = 0
        val candidate = t.inspect(t.PACKAGE, "1.4.4", 10, release) { url, cap ->
            requests++
            assertEquals(base + t.DESCRIPTOR_NAME, url)
            assertEquals(t.MAX_DESCRIPTOR_BYTES, cap)
            OriginalUpdateTrust.DescriptorResponse(200, null, descriptor)
        }
        assertNotNull(candidate)
        assertEquals(11, candidate!!.descriptor.code)
        assertEquals(1, requests)
    }

    @Test fun decoderDoesNotGrantTrustBeforeStageAAdmission() {
        val release = decode(json())!!
        // The typed REST decoder accepts structurally valid data, but Stage A
        // independently checks installed identity/version, metadata, descriptor digest and pin.
        var requests = 0
        val fake = OriginalUpdateTrust.DescriptorTransport { _, _ ->
            requests++
            OriginalUpdateTrust.DescriptorResponse(404, null, byteArrayOf())
        }
        assertNull(t.inspect("cn.levanll.inventory.next", "1.4.4", 10, release, fake))
        assertEquals(0, requests)
        assertNull(t.inspect(t.PACKAGE, "1.4.5", 10, release, fake))
        assertEquals(0, requests)
        assertNull(t.inspect(t.PACKAGE, "1.4.4", 10, release, fake))
        assertEquals(1, requests)
    }
}
