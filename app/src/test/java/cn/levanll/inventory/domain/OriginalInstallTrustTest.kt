package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class OriginalInstallTrustTest {
    private val t = OriginalUpdateTrust
    private val pin = listOf(t.SIGNER)
    private val fresh = mapOf(OriginalUpdateCheckPolicy.ENABLED to true, OriginalUpdateCheckPolicy.LAST_CHECK to 100L)
    private val hash = "ab".repeat(32)
    private fun candidate() = OriginalUpdateTrust.Candidate(
        OriginalUpdateTrust.Descriptor("1.4.5", 11, "12".repeat(20), "InventoryLedger-1.4.5.apk", 12345, hash),
        "https://github.com/Levanll/InventoryLedger/releases/download/v1.4.5/InventoryLedger-1.4.5.apk"
    )
    private fun completion() = OriginalUpdateCheckSession.Completion.Verified(candidate())
    private fun installed() = OriginalInstallTrust.Identity(t.PACKAGE, "1.4.4", 10, pin, debuggable = false)
    private fun archive() = OriginalInstallTrust.ArchiveObservation(
        12345, hash, OriginalInstallTrust.Identity(t.PACKAGE, "1.4.5", 11, pin, debuggable = false), true
    )

    @Test fun exactOriginalInstalledAndArchiveTrustMustAgreeWithCandidate() {
        val ok = OriginalInstallTrust.check(candidate(), installed(), archive())!!
        assertEquals(installed(), ok.installed)
        assertEquals(archive(), ok.archive)
        for (bad in listOf(
            installed().copy(packageName = t.PACKAGE + ".next"),
            installed().copy(versionName = "1.4.5"),
            installed().copy(versionName = "01.4.4"),
            installed().copy(versionCode = 11), installed().copy(versionCode = 0),
            installed().copy(versionCode = 2_100_000_001L),
            installed().copy(signerSha256 = emptyList()),
            installed().copy(signerSha256 = listOf("aa".repeat(32))),
            installed().copy(signerSha256 = listOf(t.SIGNER, t.SIGNER)),
            installed().copy(signerSha256 = listOf(t.SIGNER, "aa".repeat(32)))
        )) assertNull(OriginalInstallTrust.check(candidate(), bad, archive()))
    }

    @Test fun archiveExactCodeVersionFullSignerAndVerificationRequired() {
        val a = archive()
        for (bad in listOf(
            a.copy(signatureVerified = false), a.copy(bytes = 12344), a.copy(bytes = 12346),
            a.copy(bytes = 0), a.copy(bytes = t.MAX_APK_BYTES + 1),
            a.copy(sha256 = "ab".repeat(31) + "ac"), a.copy(sha256 = hash.uppercase()),
            a.copy(identity = a.identity.copy(packageName = t.PACKAGE + ".next")),
            a.copy(identity = a.identity.copy(versionName = "1.4.6")),
            a.copy(identity = a.identity.copy(versionCode = 10)),
            a.copy(identity = a.identity.copy(versionCode = 12)),
            a.copy(identity = a.identity.copy(signerSha256 = emptyList())),
            a.copy(identity = a.identity.copy(signerSha256 = listOf("aa".repeat(32)))),
            a.copy(identity = a.identity.copy(signerSha256 = listOf(t.SIGNER, "aa".repeat(32)))),
            a.copy(identity = a.identity.copy(signerSha256 = listOf(t.SIGNER, t.SIGNER)))
        )) assertNull(OriginalInstallTrust.check(candidate(), installed(), bad))
    }

    @Test fun typedCandidateIsAlsoRevalidatedNotTreatedAsProof() {
        val c = candidate()
        val d = c.descriptor
        for (bad in listOf(
            c.copy(apkUrl = c.apkUrl + "?extra=1"),
            c.copy(apkUrl = c.apkUrl.replace("github.com", "evil.invalid")),
            c.copy(descriptor = d.copy(apkName = "InventoryLedger-Next-1.4.5.apk")),
            c.copy(descriptor = d.copy(version = "1.4.4")),
            c.copy(descriptor = d.copy(sourceCommit = "0".repeat(40))),
            c.copy(descriptor = d.copy(sourceCommit = "x".repeat(40))),
            c.copy(descriptor = d.copy(code = 10)),
            c.copy(descriptor = d.copy(code = 2_100_000_001)),
            c.copy(descriptor = d.copy(bytes = 0)),
            c.copy(descriptor = d.copy(bytes = t.MAX_APK_BYTES + 1)),
            c.copy(descriptor = d.copy(sha256 = hash.uppercase()))
        )) assertNull(OriginalInstallTrust.check(bad, installed(), archive()))
    }

    @Test fun signerListSnapshotRejectsThirdPartyAppearancesAndIsDetached() {
        val backing = mutableListOf(t.SIGNER, "aa".repeat(32))
        var firstSizeRead = true
        // First observed size is two, then third entry appears. Owned
        // snapshot must still reject it rather than select the trusted member.
        val changing = object : AbstractList<String>() {
            override val size: Int
                get() {
                    val observed = backing.size
                    if (firstSizeRead) {
                        firstSizeRead = false
                        backing.add("bb".repeat(32))
                    }
                    return observed
                }
            override fun get(index: Int) = backing[index]
        }
        assertNull(OriginalInstallTrust.check(candidate(), installed().copy(signerSha256 = changing), archive()))
        assertEquals(3, backing.size)
        val mutable = mutableListOf(t.SIGNER)
        val checked = OriginalInstallTrust.check(candidate(), installed().copy(signerSha256 = mutable), archive())!!
        mutable.add("aa".repeat(32))
        assertEquals(pin, checked.installed.signerSha256)
    }

    @Test fun initialSingletonGrowthCannotHideForeignSignerInInstalledOrArchive() {
        fun changing(): Pair<List<String>, MutableList<String>> {
            val backing = mutableListOf(t.SIGNER)
            var firstSizeRead = true
            val list = object : AbstractList<String>() {
                override val size: Int
                    get() {
                        val observed = backing.size
                        if (firstSizeRead) {
                            firstSizeRead = false
                            backing.add("aa".repeat(32))
                        }
                        return observed
                    }
                override fun get(index: Int) = backing[index]
            }
            return list to backing
        }
        val (installedChanging, installedBacking) = changing()
        assertNull(OriginalInstallTrust.check(candidate(),
            installed().copy(signerSha256 = installedChanging), archive()))
        assertEquals(listOf(t.SIGNER, "aa".repeat(32)), installedBacking)

        val (archiveChanging, archiveBacking) = changing()
        val a = archive()
        assertNull(OriginalInstallTrust.check(candidate(), installed(),
            a.copy(identity = a.identity.copy(signerSha256 = archiveChanging))))
        assertEquals(listOf(t.SIGNER, "aa".repeat(32)), archiveBacking)

        val malformed = object : AbstractList<String>() {
            override val size = 1
            override fun get(index: Int): String = throw IllegalStateException("synthetic malformed signer observation")
        }
        assertNull(OriginalInstallTrust.check(candidate(),
            installed().copy(signerSha256 = malformed), archive()))
        assertNull(OriginalInstallTrust.check(candidate(), installed(),
            a.copy(identity = a.identity.copy(signerSha256 = malformed))))
    }

    @Test fun exactCurrentCompletionReceiptAndExplicitOneShotConfirmationOnly() {
        val s = OriginalInstallSession()
        val c = completion()
        val equalButDifferent = completion()
        assertEquals(c, equalButDifferent)
        assertNotSame(c, equalButDifferent)
        assertNull(s.select(c, equalButDifferent, fresh))
        assertNull(s.select(c, c, emptyMap()))
        assertNull(s.select(c, c, mapOf(OriginalUpdateCheckPolicy.ENABLED to true)))
        val selected = s.select(c, c, fresh)!!
        val token = Any()
        val receipt = s.acceptReceipt(selected, c, token, installed(), archive(), fresh)!!
        assertNull(s.acceptReceipt(selected, c, token, installed(), archive(), fresh))
        assertNull(s.confirm(receipt, c, token, installed(), archive(), fresh, false))
        val permit = s.confirm(receipt, c, token, installed(), archive(), fresh, true)!!
        assertSame(receipt, permit.receipt)
        assertNull(s.confirm(receipt, c, token, installed(), archive(), fresh, true))
    }

    @Test fun changedFileArchiveInstalledOrCompletionInvalidatesCurrentReceipt() {
        val s = OriginalInstallSession()
        val c = completion()
        for (kind in 0..5) {
            val selected = s.select(c, c, fresh)!!
            val token = Any()
            val receipt = s.acceptReceipt(selected, c, token, installed(), archive(), fresh)!!
            val current = if (kind == 0) completion() else c
            val file = if (kind == 1) Any() else token
            val i = if (kind == 2) installed().copy(versionName = "1.4.3", versionCode = 9) else installed()
            val a = if (kind == 3) archive().copy(sha256 = "aa".repeat(32)) else archive()
            val consent = when (kind) {
                4 -> mapOf(OriginalUpdateCheckPolicy.ENABLED to false)
                5 -> fresh + (OriginalUpdateCheckPolicy.LAST_CHECK to 101L)
                else -> fresh
            }
            assertNull(s.confirm(receipt, current, file, i, a, consent, true))
            assertNull(s.confirm(receipt, c, token, installed(), archive(), fresh, true))
        }
    }

    @Test fun revocationCannotBeUndoneByReenableOrStaleCallbacksToReplacedOwner() {
        val s = OriginalInstallSession()
        val a = completion()
        val selected = s.select(a, a, fresh)!!
        val token = Any()
        val receipt = s.acceptReceipt(selected, a, token, installed(), archive(), fresh)!!
        assertSame(selected, s.invalidateIfChanged(a, mapOf(OriginalUpdateCheckPolicy.ENABLED to false)))
        assertNull(s.confirm(receipt, a, token, installed(), archive(), fresh, true))
        val b = completion()
        val other = s.select(b, b, fresh)!!
        val otherToken = Any()
        val nextReceipt = s.acceptReceipt(other, b, otherToken, installed(), archive(), fresh)!!
        assertFalse(s.cancel(selected))
        assertNull(s.acceptReceipt(selected, a, token, installed(), archive(), fresh))
        assertNull(s.confirm(receipt, a, token, installed(), archive(), fresh, true))
        assertNotNull(s.confirm(nextReceipt, b, otherToken, installed(), archive(), fresh, true))
    }

    @Test fun failedReceiptRequiresNewExplicitSelectionAndDisposedOwnerCannotStart() {
        val s = OriginalInstallSession()
        val c = completion()
        val selected = s.select(c, c, fresh)!!
        val token = Any()
        assertNull(s.acceptReceipt(selected, c, token, installed(), archive().copy(signatureVerified = false), fresh))
        assertNull(s.acceptReceipt(selected, c, token, installed(), archive(), fresh))
        val again = s.select(c, c, fresh)!!
        assertSame(again, s.dispose())
        assertNull(s.acceptReceipt(again, c, token, installed(), archive(), fresh))
        assertNull(s.select(c, c, fresh))
    }

    @Test fun trustedProductionPinDoesNotAdmitDebuggableInstalledOrArchive() {
        assertNull(OriginalInstallTrust.check(candidate(), installed().copy(debuggable=true), archive()))
        assertNull(OriginalInstallTrust.check(candidate(), installed(),
            archive().copy(identity=archive().identity.copy(debuggable=true))))
        assertNotNull(OriginalInstallTrust.check(candidate(),installed(),archive()))
    }
}
