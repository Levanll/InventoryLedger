package cn.levanll.inventory.domain.recovery

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RecoveryPreflightV1Test {
    private fun fixture(): ByteArray {
        val fixturePath = "scripts/recovery_contract_fixture_v1.json"
        val cwd = File(System.getProperty("user.dir"))
        val candidates = listOf(File(cwd, fixturePath), File(cwd.parentFile ?: cwd, fixturePath))
            .map { it.canonicalFile }.distinct().filter { it.isFile }
        assertEquals("Exactly one checked-in synthetic contract fixture required", 1, candidates.size)
        return candidates.single().readBytes()
    }

    private fun sample(): RecoverySnapshotV1 = RecoverySnapshotDecoderV1.decode(fixture())
    private fun codes(rows: Map<RecoveryPreflightFinding, Int>) = rows.entries.associate { it.key.code to it.value }

    private val baseWarnings = mapOf(
        "opaque_image_uri" to 1,
        "stale_barcode_memo_category" to 1,
        "stale_category_rule_category" to 1,
        "stale_item_category" to 1,
        "stale_last_category" to 1
    )

    private fun assertCounts(
        raw: ByteArray,
        blockers: Map<String, Int>,
        warnings: Map<String, Int>
    ) {
        val before = raw.copyOf()
        val report = RecoveryPreflightV1.inspect(raw)
        assertEquals(blockers, codes(report.blockers))
        assertEquals(warnings, codes(report.warnings))
        assertEquals(blockers.keys.sorted(), report.blockers.keys.map { it.code })
        assertEquals(warnings.keys.sorted(), report.warnings.keys.map { it.code })
        assertEquals(report, RecoveryPreflightV1.inspect(raw))
        assertArrayEquals("Inspection never modifies caller bytes", before, raw)
    }

    private fun assertModel(
        model: RecoverySnapshotV1,
        blockers: Map<String, Int>,
        warnings: Map<String, Int> = baseWarnings
    ) = assertCounts(model.encode(), blockers, warnings)

    private fun withMemo(model: RecoverySnapshotV1, key: String, value: String?) = model.copy(
        memos = model.memos.filterNot { it.key == key } +
            (value?.let { listOf(RecoveryFormMemoRow(key, it, model.createdAt)) } ?: emptyList())
    )

    @Test fun checkedInPythonFixtureWarningsMatchAndNoQuarantine() {
        // Same canonical fixture and expected warning categories as the Python v1 contract.
        val raw = fixture()
        assertCounts(raw, emptyMap(), baseWarnings)
        val report = RecoveryPreflightV1.inspect(raw)
        // No names/notes/category IDs/URI paths are report values or free-form keys.
        assertFalse(report.toString().contains("Synthetic"))
        assertFalse(report.toString().contains("content://"))
        assertFalse(report.toString().contains("9007199254740993"))
        assertEquals(baseWarnings.keys, codes(report.warnings).keys)
    }

    @Test fun futureCategoryBindingParityPreservesStaleWarnings() {
        val p = sample()
        assertModel(p.copy(sequences = p.sequences.copy(category = 3)), mapOf(
            "future_category_binding_item" to 1,
            "future_category_binding_category_rule" to 1,
            "future_category_binding_barcode_memo" to 1,
            "future_category_binding_last_memo" to 1
        ))
        // References equal to the high water are stale warnings, not future bindings.
        assertModel(p.copy(sequences = p.sequences.copy(category = 77)), emptyMap())
    }

    @Test fun everyExhaustedAutoSequenceIsQuarantinedIndependentlyAndTogether() {
        val p = sample()
        val seq = p.sequences
        val cases = listOf(
            seq.copy(category = Long.MAX_VALUE) to "exhausted_sequence_category",
            seq.copy(item = Long.MAX_VALUE) to "exhausted_sequence_item",
            seq.copy(stockRecord = Long.MAX_VALUE) to "exhausted_sequence_stock_record",
            seq.copy(categoryRule = Long.MAX_VALUE) to "exhausted_sequence_category_rule",
            seq.copy(barcodeMemo = Long.MAX_VALUE) to "exhausted_sequence_barcode_memo"
        )
        cases.forEach { (changed, code) -> assertModel(p.copy(sequences = changed), mapOf(code to 1)) }
        assertModel(p.copy(sequences = RecoverySequences(Long.MAX_VALUE, Long.MAX_VALUE,
            Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE)), cases.associate { it.second to 1 })
    }

    @Test fun exactSeedMemoParityRefusesNoncanonicalOrMissingVersion() {
        val p = sample()
        for (value in listOf(null, "1", "02", "garbage", "3", "2147483648", "+2", " 2", "2 ", "２")) {
            assertModel(withMemo(p, "seed_version", value), mapOf("unsupported_seed_version" to 1))
        }
        assertModel(withMemo(p, "seed_version", "2"), emptyMap())
    }

    @Test fun thresholdMemoParityFiniteAsciiDecimalOnly() {
        val p = sample()
        for (value in listOf("NaN", "+NaN", "Infinity", "-Infinity", "1e999", "0x1.0p1024",
            "garbage", "-1", " 2 ", "1_000", "1f", "１", "1\u0085", "", "0".repeat(65))) {
            assertModel(withMemo(p, "default_low_threshold", value), mapOf("unsupported_default_threshold" to 1))
        }
        // Underflow and signed zero mirror the Python float comparison (<0).
        for (value in listOf("0", "-0.0", "2.5", "1e-3", "+2", "1.", ".5", "1E+2",
            "0".repeat(64), "1e-999", "-1e-999")) {
            assertModel(withMemo(p, "default_low_threshold", value), emptyMap())
        }
        assertModel(withMemo(p, "default_low_threshold", null), emptyMap())
    }

    @Test fun lastCategoryMemoUsesExactPositiveCanonicalLong() {
        val p = sample()
        for (value in listOf("099", "0", "-1", "+1", " 1", "1 ", "１", "9223372036854775808", "")) {
            assertModel(withMemo(p, "last_category_id", value), mapOf("unsupported_last_category_memo" to 1))
        }
        assertModel(withMemo(p, "last_category_id", "1"), emptyMap(), baseWarnings - "stale_last_category")
        assertModel(withMemo(p, "last_category_id", "77"), emptyMap())
        assertModel(withMemo(p, "last_category_id", "78"), mapOf("future_category_binding_last_memo" to 1))
        assertModel(withMemo(p, "last_category_id", null), emptyMap(), baseWarnings - "stale_last_category")
    }

    @Test fun categoryDepthNegativeBalancesAndIncompleteExpiryCountInBothMaps() {
        val p = sample()
        val changed = p.copy(
            categories = p.categories.map { if (it.id == 1L) it.copy(depth = 2) else it },
            items = p.items.map {
                if (it.id == 11L) it.copy(quantity = -1.0, expiryEnabled = true,
                    productionDate = null, shelfLifeDays = 0)
                else it.copy(quantity = -2.0, expiryEnabled = false, productionDate = null, shelfLifeDays = null)
            },
            records = p.records.map {
                when (it.id) {
                    21L -> it.copy(beforeQty = -1.0, afterQty = -2.0)
                    22L -> it.copy(afterQty = -1.0)
                    else -> it
                }
            }
        )
        val both = mapOf(
            "category_depth_mismatch" to 2, // changed root and its stored-depth child
            "negative_item_quantity" to 2, // includes retained soft-deleted item
            "negative_record_balance" to 2, // two negative balances in one record count once
            "incomplete_expiry" to 1       // expiry-disabled incomplete values are not a warning
        )
        assertModel(changed, both, baseWarnings + both)
    }

    @Test fun signedZeroAndNullableOpaqueUrisRemainAdvisoryOnly() {
        val p = sample()
        val changed = p.copy(
            items = p.items.map { it.copy(quantity = -0.0, imageUri = "", expiryEnabled = false) },
            records = p.records.map { it.copy(beforeQty = -0.0, afterQty = -0.0) }
        )
        assertModel(changed, emptyMap(), baseWarnings + ("opaque_image_uri" to 2))
    }

    @Test fun noQuarantineDoesNotImplyRestorePermissionAndEmptyPayloadStillChecksSeed() {
        val p = RecoverySnapshotV1(0L, "synthetic", RecoverySequences(0, 0, 0, 0, 0),
            emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        assertModel(p, mapOf("unsupported_seed_version" to 1), emptyMap())
        assertModel(withMemo(p, "seed_version", "2"), emptyMap(), emptyMap())
    }

    private fun reject(raw: ByteArray, code: String) {
        val before = raw.copyOf()
        try {
            RecoveryPreflightV1.inspect(raw)
            fail("Expected strict decoder rejection: $code")
        } catch (e: IllegalArgumentException) {
            assertEquals(code, e.message)
        }
        assertArrayEquals(before, raw)
    }

    @Test fun invalidBytesAndDigestNeverProduceAPartialReport() {
        reject(byteArrayOf(), "byte_limit")
        reject(byteArrayOf(0xc3.toByte(), 0x28), "utf8")
        reject(ByteArray(RecoveryWire.MAX_BYTES + 1), "byte_limit")
        val fixtureText = fixture().toString(Charsets.UTF_8)
        val digest = "11a8498ea9f168285bde42f80c6a2a33353936f3db198f4dd733dc9782a65aff"
        assertTrue(fixtureText.contains(digest))
        reject(fixtureText.replace(digest, "0".repeat(64)).toByteArray(Charsets.UTF_8), "digest")
    }
}
