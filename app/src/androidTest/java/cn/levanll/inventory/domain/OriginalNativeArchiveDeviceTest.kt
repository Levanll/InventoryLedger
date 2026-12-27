package cn.levanll.inventory.domain

import android.os.Build
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/** Fresh hosted API24/API34 only. No network, installer, real data or release signer. */
class OriginalNativeArchiveDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val max = OriginalUpdateTrust.MAX_APK_BYTES
    private val root get() = File(context.cacheDir.canonicalFile, "original-update-owned")
    private val source get() = File(context.applicationInfo.sourceDir)
    private fun arg(key: String): String = args.getString(key) ?: error("Missing fixture argument")
    private fun positiveLong(key: String): Long {
        val text = arg(key)
        require(text.matches(Regex("[1-9][0-9]{0,18}")))
        return text.toLong()
    }
    private fun shaArg(key: String): String = arg(key).also { require(it.matches(Regex("[0-9a-f]{64}"))) }
    private fun sha(input: InputStream, expected: Long): String {
        require(expected in 1L..max)
        val digest = MessageDigest.getInstance("SHA-256")
        input.use {
            var count = 0L
            val buffer = ByteArray(8192)
            while (true) {
                val limit = minOf(buffer.size.toLong(), expected - count + 1L).toInt()
                val n = it.read(buffer, 0, limit)
                if (n == -1) break
                require(n in 1..limit && n.toLong() <= expected - count)
                digest.update(buffer, 0, n)
                count += n
            }
            assertEquals(expected, count)
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    private fun readSmall(input: InputStream, expected: Int): ByteArray {
        require(expected in 1..128)
        return input.use {
            val bytes = ByteArray(expected + 1)
            var count = 0
            while (true) {
                val n = it.read(bytes, count, bytes.size - count)
                if (n == -1) break
                require(n in 1..(bytes.size - count))
                count += n
                require(count <= expected)
            }
            assertEquals(expected, count)
            bytes.copyOf(expected)
        }
    }
    private fun files(): List<File> {
        if (!root.exists()) return emptyList()
        assertTrue(root.isDirectory)
        val actual = root.listFiles() ?: error("Fixture directory unavailable")
        assertTrue(actual.size <= 3)
        return actual.toList()
    }
    private fun preflight() {
        val apiRaw = positiveLong("expectedApi")
        assertTrue(apiRaw == 24L || apiRaw == 34L)
        val api = apiRaw.toInt()
        assertEquals(api, Build.VERSION.SDK_INT)
        assertEquals(arg("expectedModel"), Build.MODEL)
        assertEquals(arg("expectedHardware"), Build.HARDWARE)
        assertEquals(arg("expectedFingerprint"), Build.FINGERPRINT)
        assertEquals("ranchu", Build.HARDWARE)
        assertEquals("cn.levanll.inventory", context.packageName)
        assertEquals("cn.levanll.inventory.test", instrumentation.context.packageName)
        assertEquals(context.applicationInfo.uid, Process.myUid())
        assertEquals(24, context.applicationInfo.minSdkVersion)
        assertEquals(34, context.applicationInfo.targetSdkVersion)
        assertTrue((context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        assertTrue(context.databaseList().isEmpty())
        assertTrue(files().isEmpty())
        assertEquals(positiveLong("appBytes"), source.length())
        assertEquals(shaArg("appSha256"), sha(FileInputStream(source), source.length()))
        assertNotEquals(OriginalUpdateTrust.SIGNER, shaArg("debugCert"))
    }
    private fun terminal() {
        assertTrue(files().isEmpty())
        assertTrue(context.databaseList().isEmpty())
        assertEquals(shaArg("appSha256"), sha(FileInputStream(source), positiveLong("appBytes")))
    }
    private fun marker(value: String) {
        instrumentation.sendStatus(2, android.os.Bundle().apply { putString("original_native_archive", value) })
    }
    private fun ready(result: OriginalPrivateFileStage.Result) =
        (result as OriginalPrivateFileStage.Result.Ready).receipt

    private inner class Fixture(private val tampered: Boolean = false) : OriginalBoundedTransport.DownloadOwner {
        val expectedBytes = positiveLong("appBytes")
        val expectedSha = shaArg(if (tampered) "tamperedSha256" else "appSha256")
        val candidate = OriginalUpdateTrust.Candidate(
            OriginalUpdateTrust.Descriptor("1.4.5", 11, "12".repeat(20), "InventoryLedger-1.4.5.apk",
                expectedBytes, expectedSha),
            "https://github.com/Levanll/InventoryLedger/releases/download/v1.4.5/InventoryLedger-1.4.5.apk"
        )
        val session = OriginalInstallSession()
        val completion = OriginalUpdateCheckSession.Completion.Verified(candidate)
        val fresh = mapOf(OriginalUpdateCheckPolicy.ENABLED to true, OriginalUpdateCheckPolicy.LAST_CHECK to 100L)
        val selection = session.select(completion, completion, fresh)!!
        var live = true
        var requests = 0
        val transport = OriginalBoundedTransport { request ->
            assertEquals(candidate.apkUrl, request.url)
            assertEquals(0, requests++)
            val stream = FileInputStream(source)
            val input = if (tampered) changed(stream) else stream
            object : OriginalBoundedTransport.Response {
                override val status = 200
                override val headers = emptyList<OriginalBoundedTransport.Header>()
                override val body = input
                override fun close() { body.close() }
            }
        }
        val inspector = AndroidOriginalArchiveInspector(context, selection, this, transport)
        override fun current(selection: OriginalInstallSession.Selection) = live && selection === this.selection
        override fun authorize(selection: OriginalInstallSession.Selection, purpose: OriginalBoundedTransport.Purpose) =
            current(selection) && purpose == OriginalBoundedTransport.Purpose.APK && requests == 0

        private fun changed(inner: InputStream): InputStream {
            // Host patch contains one payload byte and changed local/central
            // CRC bytes, preserving valid ZIP_STORED layout, size and CRC.
            val rawPatch = arg("tamperPatch")
            require(rawPatch.length in 1..256)
            val patch = rawPatch.split(",").map { entry ->
                val fields = entry.split(":")
                require(fields.size == 3 && fields[0].matches(Regex("[1-9][0-9]{0,8}")) &&
                    fields[1].matches(Regex("0|[1-9][0-9]{0,2}")) &&
                    fields[2].matches(Regex("0|[1-9][0-9]{0,2}")))
                val at = fields[0].toLong()
                val original = fields[1].toInt()
                val modified = fields[2].toInt()
                require(at in 1L until expectedBytes && original in 0..255 &&
                    modified in 0..255 && original != modified)
                Triple(at, original, modified)
            }
            require(patch.size in 2..9 && patch.zipWithNext().all { it.first.first < it.second.first })
            return object : InputStream() {
                private var pos = 0L
                private var changed = 0
                override fun read(): Int = error("Unexpected unbounded read route")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = inner.read(b, off, len)
                    if (n == -1) {
                        assertEquals(patch.size, changed)
                    } else if (n > 0) {
                        while (changed < patch.size && patch[changed].first < pos + n) {
                            val (offset, original, modified) = patch[changed]
                            require(offset >= pos)
                            val index = off + (offset - pos).toInt()
                            assertEquals(original, b[index].toInt() and 255)
                            b[index] = modified.toByte()
                            changed++
                        }
                        pos += n
                    }
                    return n
                }
                override fun close() { inner.close() }
            }
        }
    }

    @Test fun fullSigningFlagPositiveAndSameLengthTamperedNegative() {
        preflight()
        marker("IDENTITY")
        val valid = Fixture()
        val r = ready(valid.inspector.download())
        assertEquals(1, files().size)
        val installed = valid.inspector.installedObservation() ?: error("Own signing observation absent")
        assertEquals("cn.levanll.inventory", installed.packageName)
        assertEquals("1.4.4", installed.versionName)
        assertEquals(10L, installed.versionCode)
        assertEquals(listOf(shaArg("debugCert")), installed.signerSha256)
        val observed = valid.inspector.archiveObservation(r) ?: error("Valid signed fixture rejected")
        assertEquals(installed, observed)
        assertEquals(AndroidOriginalArchiveInspector.MetadataOnly("cn.levanll.inventory", "1.4.4", 10L),
            valid.inspector.unsignedMetadataOnly(r))
        assertNull(valid.inspector.verify(r)) // equal debug signer is NOT production trusted.
        marker("VALID_SIGNING_FLAG_DEBUG_PIN_REJECTED")
        assertEquals(OriginalPrivateFileStage.Result.Discarded(true), valid.inspector.discard(r))
        assertTrue(files().isEmpty())

        val changed = Fixture(tampered = true)
        val bad = ready(changed.inspector.download())
        assertEquals(r.bytes, bad.bytes)
        assertNotEquals(r.sha256, bad.sha256)
        assertEquals(shaArg("tamperedSha256"), bad.sha256)
        // Host independently verifies this exact same-length payload change
        // is a signing digest mismatch; metadata-only parsing must still pass.
        assertEquals(AndroidOriginalArchiveInspector.MetadataOnly("cn.levanll.inventory", "1.4.4", 10L),
            changed.inspector.unsignedMetadataOnly(bad))
        marker("TAMPER_METADATA_ONLY_VALID")
        assertNull(changed.inspector.archiveObservation(bad))
        assertNull(changed.inspector.verify(bad))
        marker("TAMPER_SIGNING_FLAG_REJECTED")
        assertEquals(OriginalPrivateFileStage.Result.Discarded(true), changed.inspector.discard(bad))
        terminal()
        marker("TERMINAL_NO_INSTALL_NO_DB")
    }

    @Test fun exclusiveSealedFdAndForeignPathReplacementRefused() {
        preflight()
        marker("IDENTITY")
        val store = AndroidPrivateUpdateStore(context)
        val token = Any()
        val lease = store.createExclusive(token)
        assertSame(token, lease.token)
        val payload = "owned synthetic bytes".toByteArray()
        lease.openWriter().use { it.write(payload) }
        assertTrue(lease.seal())
        assertArrayEquals(payload, readSmall(lease.openSealedRead(), payload.size))
        val file = files().single()
        val held = File(root, UUID.randomUUID().toString() + ".held")
        var heldOwned = false
        var sentinelOwned = false
        try {
            assertTrue(file.renameTo(held))
            heldOwned = true
            assertTrue(file.createNewFile())
            sentinelOwned = true
            val foreign = "unrelated synthetic sentinel".toByteArray()
            file.writeBytes(foreign)
            var opened = false
            try { lease.openSealedRead().also { opened = true }.close() }
            catch (_: Exception) { /* strict refusal */ }
            assertFalse("replacement stream was opened", opened)
            try { assertFalse(lease.discard()) }
            catch (_: Exception) { /* strict refusal */ }
            assertArrayEquals(foreign, readSmall(FileInputStream(file), foreign.size))
            assertArrayEquals(payload, readSmall(FileInputStream(held), payload.size))
            marker("FOREIGN_PATH_NOT_READ_OR_DELETED")
        } finally {
            // These two names are exclusively created by this fresh fixture;
            // no scanning or unrelated production cleanup.
            if (sentinelOwned) assertTrue(file.delete())
            if (heldOwned) assertTrue(held.delete())
        }
        terminal()
        marker("TERMINAL_NO_INSTALL_NO_DB")
    }

    @Test fun nativeCloseFailureNeverRetriesOrDeletesUncertainObject() {
        preflight()
        marker("IDENTITY")
        // The injected trusted test closer actually closes once, then reports
        // failure. Production cannot distinguish that from an uncertain close.
        val phases = listOf("INITIAL", "WRITER", "SEAL", "READ", "PM", "ANCHOR")
        for (phase in phases) {
            val failAt = when (phase) {
                "INITIAL", "WRITER" -> 1
                "SEAL" -> 2
                else -> 3
            }
            var closes = 0
            val seen = java.util.Collections.newSetFromMap(
                java.util.IdentityHashMap<java.io.FileDescriptor, Boolean>())
            val store = AndroidPrivateUpdateStore(context) { fd ->
                assertTrue("descriptor close repeated", seen.add(fd))
                android.system.Os.close(fd)
                closes++
                if (closes == failAt) throw java.io.IOException("fixture close uncertainty")
            }
            val token = Any()
            val lease = store.createExclusive(token)
            val file = files().single()
            try {
                try {
                    if (phase == "INITIAL") {
                        lease.discard()
                    } else {
                        lease.openWriter().use { out ->
                            if (phase == "PM") {
                                FileInputStream(source).use { input ->
                                    val buf = ByteArray(8192)
                                    var count = 0L
                                    val expected = positiveLong("appBytes")
                                    while (true) {
                                        val n = input.read(buf, 0, minOf(buf.size.toLong(), expected - count + 1L).toInt())
                                        if (n == -1) break
                                        require(n > 0 && n.toLong() <= expected - count)
                                        out.write(buf, 0, n)
                                        count += n
                                    }
                                    assertEquals(expected, count)
                                }
                            } else out.write(byteArrayOf(1, 2, 3))
                        }
                        assertTrue(lease.seal())
                        when (phase) {
                            "READ" -> lease.openSealedRead().use { assertEquals(1, it.read()) }
                            "PM" -> store.archiveInfo(token, AndroidOriginalArchiveInspector.signingFlags())
                            "ANCHOR" -> lease.discard()
                            else -> Unit
                        }
                    }
                    fail("close failure was treated as success")
                } catch (_: java.io.IOException) { /* exact injected uncertainty */ }
                val afterFailure = if (phase == "INITIAL") failAt + 1 else failAt
                assertEquals(afterFailure, closes)
                assertFalse(lease.seal())
                var opened = false
                try { lease.openSealedRead().also { opened = true }.close() }
                catch (_: Exception) { /* sticky refusal */ }
                assertFalse(opened)
                try {
                    store.archiveInfo(token, AndroidOriginalArchiveInspector.signingFlags())
                    fail("PM effect admitted after close uncertainty")
                } catch (_: Exception) { /* sticky refusal */ }
                assertFalse(lease.discard())
                val terminalCloses = if (phase == "ANCHOR") failAt else failAt + 1
                assertEquals("never-attempted anchor closes once; failed FD never retried", terminalCloses, closes)
                assertFalse(lease.discard())
                assertEquals(terminalCloses, closes)
                if (phase == "ANCHOR") assertFalse(file.exists()) else assertTrue(file.exists())
                marker("CLOSE_UNCERTAIN_" + phase)
            } finally {
                // The fixture knows it created this exact private pathname;
                // product intentionally never unlinks on physical uncertainty.
                // The known never-attempted independent anchor is abandoned
                // only after active operations drain; no failed FD retry.
                if (file.exists()) assertTrue(file.delete())
            }
            assertTrue(files().isEmpty())
        }
        // Preserve terminal priority if abandonment itself fails after
        // the initial writer close has already reported ordinary uncertainty.
        var fatalCloses = 0
        val fatalStore = AndroidPrivateUpdateStore(context) { fd ->
            android.system.Os.close(fd)
            fatalCloses++
            if (fatalCloses == 1) throw java.io.IOException("fixture ordinary")
            throw AssertionError("fixture fatal abandonment")
        }
        val fatalLease = fatalStore.createExclusive(Any())
        val fatalFile = files().single()
        try {
            try { fatalLease.discard(); fail("fatal abandonment swallowed") }
            catch (e: AssertionError) {
                assertEquals("fixture fatal abandonment", e.message)
                assertTrue(e.suppressed.any { it is java.io.IOException })
            }
            assertEquals(2, fatalCloses)
            assertFalse(fatalLease.discard())
            assertEquals(2, fatalCloses)
            assertTrue(fatalFile.exists())
            marker("ABANDONMENT_TERMINAL_PRIORITY")
        } finally { assertTrue(fatalFile.delete()) }
        terminal()
        marker("TERMINAL_NO_INSTALL_NO_DB")
    }

    @Test fun unlinkedObjectAnchorPreventsPathInodeReuseAndForeignCleanup() {
        preflight()
        marker("IDENTITY")
        var closes = 0
        val store = AndroidPrivateUpdateStore(context) { fd -> android.system.Os.close(fd); closes++ }
        val lease = store.createExclusive(Any())
        lease.openWriter().use { it.write(byteArrayOf(3, 4, 5)) }
        assertTrue(lease.seal())
        val file = files().single()
        val old = android.system.Os.lstat(file.path)
        // Entirely synthetic owned fixture, not user file. The lease retains
        // an independently opened read-only anchor to the unlinked original.
        assertTrue(file.delete())
        assertTrue(file.createNewFile())
        val sentinel = byteArrayOf(6, 7, 8)
        try {
            file.writeBytes(sentinel)
            val replacement = android.system.Os.lstat(file.path)
            assertTrue(old.st_dev != replacement.st_dev || old.st_ino != replacement.st_ino)
            var opened = false
            try { lease.openSealedRead().also { opened = true }.close() }
            catch (_: Exception) { /* exact refusal */ }
            assertFalse(opened)
            assertFalse(lease.discard())
            assertEquals(3, closes) // writer + seal FD + abandoned independent anchor
            assertFalse(lease.discard())
            assertEquals(3, closes)
            assertArrayEquals(sentinel, readSmall(FileInputStream(file), sentinel.size))
            marker("ANCHOR_UNLINK_REPLACEMENT_REFUSED")
        } finally { assertTrue(file.delete()) }
        terminal()
        marker("TERMINAL_NO_INSTALL_NO_DB")
    }

    @Test fun activeOperationsRefuseDiscardAndEarlyIdentityFailureAbandonsBothFds() {
        preflight()
        marker("IDENTITY")
        var closes = 0
        lateinit var active: OriginalPrivateFileStage.Lease
        val store = AndroidPrivateUpdateStore(context) { fd ->
            // Reentrant discard must not close the anchor during writer,
            // seal, read or terminal anchor close itself.
            assertFalse(active.discard())
            android.system.Os.close(fd)
            closes++
        }
        active = store.createExclusive(Any())
        val writer = active.openWriter()
        assertFalse(active.discard())
        assertEquals(0, closes)
        writer.use { it.write(byteArrayOf(9, 8, 7)) }
        assertEquals(1, closes)
        assertTrue(active.seal())
        assertEquals(2, closes)
        val reader = active.openSealedRead()
        assertFalse(active.discard())
        assertEquals(2, closes)
        reader.use { assertEquals(9, it.read()) }
        assertEquals(3, closes)
        assertTrue(active.discard())
        assertEquals(4, closes)
        assertFalse(active.discard())
        assertEquals(4, closes)
        assertTrue(files().isEmpty())
        marker("ACTIVE_DISCARD_REFUSED")

        var earlyCloses = 0
        val earlyStore = AndroidPrivateUpdateStore(context) { fd -> android.system.Os.close(fd); earlyCloses++ }
        val early = earlyStore.createExclusive(Any())
        val path = files().single()
        val original = android.system.Os.lstat(path.path)
        assertTrue(path.delete())
        assertTrue(path.createNewFile())
        val sentinel = byteArrayOf(4, 5, 6)
        try {
            path.writeBytes(sentinel)
            val replacement = android.system.Os.lstat(path.path)
            assertTrue(original.st_dev != replacement.st_dev || original.st_ino != replacement.st_ino)
            var opened = false
            try { early.openWriter().also { opened = true }.close() }
            catch (_: Exception) { /* exact identity refusal before returning writer */ }
            assertFalse(opened)
            assertEquals(0, earlyCloses)
            assertFalse(early.discard())
            assertEquals(2, earlyCloses) // never-opened writer + independent anchor
            assertFalse(early.discard())
            assertEquals(2, earlyCloses)
            assertArrayEquals(sentinel, readSmall(FileInputStream(path), sentinel.size))
            marker("EARLY_IDENTITY_BOTH_FDS_ABANDONED_NO_UNLINK")
        } finally { assertTrue(path.delete()) }
        terminal()
        marker("TERMINAL_NO_INSTALL_NO_DB")
    }

    @Test fun staleAndForgedReceiptCannotReadOrDeleteCurrentOwnedObject() {
        preflight()
        marker("IDENTITY")
        val f = Fixture()
        val r = ready(f.inspector.download())
        val forged = OriginalPrivateFileStage.Receipt(r.selection, r.fileToken, r.bytes, r.sha256)
        assertNull(f.inspector.archiveObservation(forged))
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, f.inspector.discard(forged))
        assertEquals(1, files().size)
        f.live = false
        assertNull(f.inspector.archiveObservation(r))
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, f.inspector.discard(r))
        terminal()
        marker("STALE_AND_FORGED_REFUSED")
        marker("TERMINAL_NO_INSTALL_NO_DB")
    }
}
