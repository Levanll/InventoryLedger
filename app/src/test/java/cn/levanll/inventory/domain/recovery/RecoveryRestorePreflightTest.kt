package cn.levanll.inventory.domain.recovery

import org.junit.Assert.*
import org.junit.Test

class RecoveryRestorePreflightTest {
    // Exact synthetic fixture from scripts/recovery_contract_fixture_v1.json.
    private val fixture = """{"payload":{"app_version":"synthetic","counts":{"barcode_memo":1,"category":3,"category_rule":1,"form_memo":4,"item":2,"stock_record":4},"created_at":"1760000000000","format":"inventoryledger.logical-recovery","format_version":1,"room_schema":4,"sequences":{"barcode_memo":"41","category":"77","category_rule":"31","item":"9007199254740994","stock_record":"24"},"tables":{"barcode_memo":[{"barcode":"QA0001","brand":null,"category_id":"77","hit_count":1,"id":"41","name":"Synthetic 茶","source":"local","spec":"100 g","updated_at":"1760000000000"}],"category":[{"created_at":"1760000000000","depth":1,"icon":null,"id":"1","name":"Synthetic root","parent_id":null,"sort":100,"source":"user"},{"created_at":"1760000000000","depth":1,"icon":null,"id":"2","name":"Synthetic root","parent_id":null,"sort":100,"source":"user"},{"created_at":"1760000000000","depth":2,"icon":null,"id":"3","name":"Synthetic sub","parent_id":"1","sort":100,"source":"user"}],"category_rule":[{"category_id":"77","hit_count":1,"id":"31","source":"learned","token":"qa","updated_at":"1760000000000","weight":"3ff0000000000000"}],"form_memo":[{"key":"last_category_id","updated_at":"1760000000000","value":"77"},{"key":"seed_version","updated_at":"1760000000000","value":"2"},{"key":"","updated_at":"1760000000000","value":"\u0000\b\t\n\f\r\u001f\\\""},{"key":"𐀀","updated_at":"1760000000000","value":"Synthetic supplementary key"}],"item":[{"barcode":"QA0001","category_id":"3","created_at":"1760000000000","deleted_at":null,"expiry_enabled":false,"id":"11","image_uri":null,"low_threshold":"8000000000000000","name":"Synthetic 茶","note":"Synthetic only\n备注","production_date":null,"quantity":"4004000000000000","shelf_life_days":null,"spec":"100 g","unit":"g","updated_at":"1760000000000"},{"barcode":"QA0001","category_id":"77","created_at":"1760000000000","deleted_at":"1760000000000","expiry_enabled":false,"id":"9007199254740993","image_uri":"content://synthetic/opaque","low_threshold":"8000000000000000","name":"Synthetic 茶","note":"Synthetic only\n备注","production_date":null,"quantity":"0000000000000000","shelf_life_days":null,"spec":"100 g","unit":"g","updated_at":"1760000000000"}],"stock_record":[{"after_qty":"3ff0000000000000","batch_id":null,"before_qty":"0000000000000000","created_at":"1760000000000","delta":"3ff0000000000000","id":"21","item_id":"11","note":"Synthetic record","reason":null,"reverted_by":"22","type":"IN"},{"after_qty":"0000000000000000","batch_id":null,"before_qty":"3ff0000000000000","created_at":"1760000000000","delta":"bff0000000000000","id":"22","item_id":"11","note":"Synthetic record","reason":"REVERT","reverted_by":null,"type":"OUT"},{"after_qty":"4004000000000000","batch_id":null,"before_qty":"0000000000000000","created_at":"1760000000000","delta":"4004000000000000","id":"23","item_id":"11","note":"Synthetic record","reason":null,"reverted_by":null,"type":"ADJUST"},{"after_qty":"3ff0000000000000","batch_id":null,"before_qty":"0000000000000000","created_at":"1760000000000","delta":"3ff0000000000000","id":"24","item_id":"9007199254740993","note":"Synthetic record","reason":null,"reverted_by":null,"type":"IN"}]}},"sha256":"11a8498ea9f168285bde42f80c6a2a33353936f3db198f4dd733dc9782a65aff"}"""
    private fun sample() = RecoverySnapshotDecoderV1.decode(fixture.toByteArray(Charsets.UTF_8))
    private val staleWarnings = mapOf(
        "opaque_image_uri" to 1, "stale_barcode_memo_category" to 1,
        "stale_category_rule_category" to 1, "stale_item_category" to 1, "stale_last_category" to 1
    )
    private fun memo(s: RecoverySnapshotV1, key: String, value: String?): RecoverySnapshotV1 =
        s.copy(memos = s.memos.filterNot { it.key == key } +
            (value?.let { listOf(RecoveryFormMemoRow(key, it, 0)) } ?: emptyList()))

    @Test fun pythonFixtureWarningsDoNotAuthorizeRestoreAndPreserveBytes() {
        val s = sample()
        val before = s.encode()
        val report = RecoveryRestorePreflight.inspect(s)
        assertFalse(report.blockedByContract)
        assertTrue(report.blockers.isEmpty())
        assertEquals(staleWarnings, report.warnings)
        assertArrayEquals(before, s.encode())
        assertEquals(listOf("opaque_image_uri", "stale_barcode_memo_category",
            "stale_category_rule_category", "stale_item_category", "stale_last_category"),
            report.warnings.keys.toList())
        assertFalse(report.toString().contains("Synthetic"))
        assertFalse(report.toString().contains("content://"))
    }

    @Test fun staleCategoryReferencesAboveHighWaterQuarantineEverySourceAndCountRows() {
        val s = sample()
        val value = s.copy(sequences = s.sequences.copy(category = 3),
            items = s.items.map { it.copy(categoryId = 77) })
        val before = value.encode()
        val report = RecoveryRestorePreflight.inspect(value)
        assertTrue(report.blockedByContract)
        assertEquals(mapOf(
            "future_category_binding_barcode_memo" to 1,
            "future_category_binding_category_rule" to 1,
            "future_category_binding_item" to 2,
            "future_category_binding_last_memo" to 1
        ), report.blockers)
        assertEquals(staleWarnings + ("stale_item_category" to 2), report.warnings)
        assertArrayEquals(before, value.encode())
        // Equality at the high-water mark is not a future-binding blocker.
        assertFalse(RecoveryRestorePreflight.inspect(value.copy(
            sequences = value.sequences.copy(category = 77))).blockedByContract)
    }

    @Test fun exhaustedSequencesAndUnsupportedSeedVersionHaveSeparateBlockers() {
        val s = memo(sample(), "seed_version", "02").copy(sequences = RecoverySequences(
            Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE))
        val report = RecoveryRestorePreflight.inspect(s)
        assertEquals(mapOf(
            "exhausted_sequence_barcode_memo" to 1, "exhausted_sequence_category" to 1,
            "exhausted_sequence_category_rule" to 1, "exhausted_sequence_item" to 1,
            "exhausted_sequence_stock_record" to 1, "unsupported_seed_version" to 1
        ), report.blockers)
        assertEquals(staleWarnings, report.warnings)
        assertEquals(mapOf("unsupported_seed_version" to 1),
            RecoveryRestorePreflight.inspect(memo(sample(), "seed_version", null)).blockers)
        for (bad in listOf("2 ", "+2", "0", "")) {
            assertEquals(mapOf("unsupported_seed_version" to 1),
                RecoveryRestorePreflight.inspect(memo(sample(), "seed_version", bad)).blockers)
        }
    }

    @Test fun lastCategoryMemoUsesExactCanonicalPositiveIdNotCoercion() {
        for (bad in listOf("", "01", "+1", "0", "-1", "-0", "1 ", "9223372036854775808", "\u0661")) {
            val report = RecoveryRestorePreflight.inspect(memo(sample(), "last_category_id", bad))
            assertEquals(mapOf("unsupported_last_category_memo" to 1), report.blockers)
            assertEquals(staleWarnings, report.warnings)
        }
        val future = RecoveryRestorePreflight.inspect(memo(sample(), "last_category_id", "78"))
        assertEquals(mapOf("future_category_binding_last_memo" to 1), future.blockers)
        assertEquals(staleWarnings, future.warnings)
        val existing = RecoveryRestorePreflight.inspect(memo(sample(), "last_category_id", "3"))
        assertFalse(existing.blockedByContract)
        assertEquals(staleWarnings - "stale_last_category", existing.warnings)
        val missing = RecoveryRestorePreflight.inspect(memo(sample(), "last_category_id", null))
        assertFalse(missing.blockedByContract)
        assertEquals(staleWarnings - "stale_last_category", missing.warnings)
        assertFalse(RecoveryRestorePreflight.inspect(memo(sample(), "last_category_id", "77")).blockedByContract)
    }

    @Test fun defaultThresholdFiniteDecimalSubsetMatchesPythonBoundaries() {
        for (ok in listOf("0", "+1", "-0", ".5", "1.", "01", "1e2",
            "1e-999", "-1e-999", "0".repeat(64))) {
            val report = RecoveryRestorePreflight.inspect(memo(sample(), "default_low_threshold", ok))
            assertFalse(report.blockedByContract)
            assertEquals(staleWarnings, report.warnings)
        }
        for (bad in listOf("0".repeat(65), "-1", "NaN", "Infinity", "+Infinity",
            "0x1.0p0", " 1", "1_000", "1e309", "-5e-324", "\u0661")) {
            val value = memo(sample(), "default_low_threshold", bad)
            val before = value.encode()
            val report = RecoveryRestorePreflight.inspect(value)
            assertEquals(mapOf("unsupported_default_threshold" to 1), report.blockers)
            assertEquals(staleWarnings, report.warnings)
            assertArrayEquals(before, value.encode())
        }
        assertFalse(RecoveryRestorePreflight.inspect(memo(sample(), "default_low_threshold", null)).blockedByContract)
    }

    @Test fun anomaliesCountEachRowOncePerCodeNeverNormalizeOrInferBalances() {
        val s = sample()
        val value = s.copy(
            categories = s.categories.map { if (it.id == 1L) it.copy(depth = 2) else it },
            items = s.items.mapIndexed { n, item ->
                if (n == 0) item.copy(quantity = -1.0, expiryEnabled = true)
                else item.copy(quantity = -1.0, expiryEnabled = true,
                    productionDate = 1760000000000L, shelfLifeDays = 0)
            },
            records = s.records.mapIndexed { n, row ->
                when (n) {
                    0 -> row.copy(beforeQty = -1.0, afterQty = -2.0)
                    1 -> row.copy(beforeQty = -1.0)
                    else -> row
                }
            }
        )
        val before = value.encode()
        val report = RecoveryRestorePreflight.inspect(value)
        val anomalies = mapOf("category_depth_mismatch" to 2, "incomplete_expiry" to 2,
            "negative_item_quantity" to 2, "negative_record_balance" to 2)
        assertEquals(anomalies, report.blockers)
        assertEquals(staleWarnings + anomalies, report.warnings)
        assertArrayEquals(before, value.encode())
        // Logical negative zero is not a negative balance. Delta is not checked
        // against sums because the normative contract does not infer precision.
        val zero = s.copy(items = s.items.map { it.copy(quantity = -0.0) },
            records = s.records.map { it.copy(beforeQty = -0.0, afterQty = 0.0, delta = 123.0) })
        assertFalse(RecoveryRestorePreflight.inspect(zero).blockedByContract)
    }

    @Test fun invalidTypedModelStillFailsClosedBeforeReporting() {
        val s = sample()
        try {
            RecoveryRestorePreflight.inspect(s.copy(categories = s.categories.map {
                if (it.id == 3L) it.copy(parentId = 999L) else it
            }))
            fail("invalid parent admitted")
        } catch (e: IllegalArgumentException) {
            assertEquals("missing_category_parent", e.message)
        }
        try {
            RecoveryRestorePreflight.inspect(s.copy(sequences = s.sequences.copy(item = 0)))
            fail("invalid sequence admitted")
        } catch (e: IllegalArgumentException) {
            assertEquals("sequence", e.message)
        }
    }

    @Test fun reportMapsAreReadOnlyAndContainNoPrivateFieldValues() {
        val report = RecoveryRestorePreflight.inspect(memo(sample(), "default_low_threshold", "private synthetic bad threshold"))
        assertEquals(mapOf("unsupported_default_threshold" to 1), report.blockers)
        assertFalse(report.toString().contains("private synthetic"))
        for (map in listOf(report.blockers, report.warnings)) {
            try {
                @Suppress("UNCHECKED_CAST")
                (map as MutableMap<String, Int>)["new"] = 1
                fail("report map is mutable")
            } catch (_: UnsupportedOperationException) {
                // Count-only result cannot be changed through an unchecked cast.
            }
        }
    }
}
