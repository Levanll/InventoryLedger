package cn.levanll.inventory.domain.recovery

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RecoverySnapshotV1Test {
    // Construct typed rows, not from a JSON parser. This mirrors the public
    // synthetic v1 fixture; compare the complete bytes to that exact file.
    private fun synthetic() = RecoverySnapshotV1(
        createdAt = 1760000000000L,
        appVersion = "synthetic",
        sequences = RecoverySequences(77L, 9007199254740994L,
            24L, 31L, 41L),
        categories = listOf(
            RecoveryCategoryRow(
                id = 1L,
                name = "Synthetic root",
                parentId = null,
                depth = 1,
                source = "user",
                icon = null,
                sort = 100,
                createdAt = 1760000000000L
            ),
            RecoveryCategoryRow(
                id = 2L,
                name = "Synthetic root",
                parentId = null,
                depth = 1,
                source = "user",
                icon = null,
                sort = 100,
                createdAt = 1760000000000L
            ),
            RecoveryCategoryRow(
                id = 3L,
                name = "Synthetic sub",
                parentId = 1L,
                depth = 2,
                source = "user",
                icon = null,
                sort = 100,
                createdAt = 1760000000000L
            )
        ),
        items = listOf(
            RecoveryItemRow(
                id = 11L,
                name = "Synthetic 茶",
                spec = "100 g",
                unit = "g",
                barcode = "QA0001",
                categoryId = 3L,
                quantity = 2.5,
                lowThreshold = -0.0,
                imageUri = null,
                note = "Synthetic only\n备注",
                expiryEnabled = false,
                productionDate = null,
                shelfLifeDays = null,
                createdAt = 1760000000000L,
                updatedAt = 1760000000000L,
                deletedAt = null
            ),
            RecoveryItemRow(
                id = 9007199254740993L,
                name = "Synthetic 茶",
                spec = "100 g",
                unit = "g",
                barcode = "QA0001",
                categoryId = 77L,
                quantity = 0.0,
                lowThreshold = -0.0,
                imageUri = "content://synthetic/opaque",
                note = "Synthetic only\n备注",
                expiryEnabled = false,
                productionDate = null,
                shelfLifeDays = null,
                createdAt = 1760000000000L,
                updatedAt = 1760000000000L,
                deletedAt = 1760000000000L
            )
        ),
        records = listOf(
            RecoveryStockRecordRow(
                id = 21L,
                itemId = 11L,
                type = "IN",
                delta = 1.0,
                beforeQty = 0.0,
                afterQty = 1.0,
                batchId = null,
                reason = null,
                note = "Synthetic record",
                revertedBy = 22L,
                createdAt = 1760000000000L
            ),
            RecoveryStockRecordRow(
                id = 22L,
                itemId = 11L,
                type = "OUT",
                delta = -1.0,
                beforeQty = 1.0,
                afterQty = 0.0,
                batchId = null,
                reason = "REVERT",
                note = "Synthetic record",
                revertedBy = null,
                createdAt = 1760000000000L
            ),
            RecoveryStockRecordRow(
                id = 23L,
                itemId = 11L,
                type = "ADJUST",
                delta = 2.5,
                beforeQty = 0.0,
                afterQty = 2.5,
                batchId = null,
                reason = null,
                note = "Synthetic record",
                revertedBy = null,
                createdAt = 1760000000000L
            ),
            RecoveryStockRecordRow(
                id = 24L,
                itemId = 9007199254740993L,
                type = "IN",
                delta = 1.0,
                beforeQty = 0.0,
                afterQty = 1.0,
                batchId = null,
                reason = null,
                note = "Synthetic record",
                revertedBy = null,
                createdAt = 1760000000000L
            )
        ),
        rules = listOf(
            RecoveryCategoryRuleRow(
                id = 31L,
                token = "qa",
                categoryId = 77L,
                weight = 1.0,
                source = "learned",
                hitCount = 1,
                updatedAt = 1760000000000L
            )
        ),
        memos = listOf(
            RecoveryFormMemoRow(
                key = "last_category_id",
                value = "77",
                updatedAt = 1760000000000L
            ),
            RecoveryFormMemoRow(
                key = "seed_version",
                value = "2",
                updatedAt = 1760000000000L
            ),
            RecoveryFormMemoRow(
                key = "",
                value = "\u0000\b\t\n\u000c\r\u001f\\\"",
                updatedAt = 1760000000000L
            ),
            RecoveryFormMemoRow(
                key = "𐀀",
                value = "Synthetic supplementary key",
                updatedAt = 1760000000000L
            )
        ),
        barcodes = listOf(
            RecoveryBarcodeMemoRow(
                id = 41L,
                barcode = "QA0001",
                name = "Synthetic 茶",
                brand = null,
                spec = "100 g",
                categoryId = 77L,
                hitCount = 1,
                source = "local",
                updatedAt = 1760000000000L
            )
        )
    )

    @Test fun exactPythonFixtureBytesAndDigest() {
        val p = synthetic()
        val fixturePath = "scripts/recovery_contract_fixture_v1.json"
        val cwd = File(System.getProperty("user.dir"))
        val candidates = listOf(File(cwd, fixturePath), File(cwd.parentFile ?: cwd, fixturePath))
            .map { it.canonicalFile }.distinct().filter { it.isFile }
        assertEquals("Expected exactly one checked-in synthetic fixture", 1, candidates.size)
        val raw = candidates.single().readBytes()
        assertTrue(raw.isNotEmpty() && raw.last() == 10.toByte())
        val encoded = p.encode()
        assertArrayEquals(raw.copyOf(raw.size - 1), encoded)
        assertEquals("11a8498ea9f168285bde42f80c6a2a33353936f3db198f4dd733dc9782a65aff",
            RecoveryWire.sha256(RecoveryWire.canonical(p.payload())))
        // SQL row enumeration need not be ordered; canonical builder sorts.
        assertArrayEquals(encoded, p.copy(categories = p.categories.reversed(),
            items = p.items.reversed(), records = p.records.reversed(), memos = p.memos.reversed()).encode())
    }

    @Test fun codePointOrderEscapesAndBinary64() {
        val obj = RecoveryWire.obj(
            "\uD800\uDC00" to RecoveryWire.text("supplementary"),
            "\uE000" to RecoveryWire.text("\u0000\b\t\n\u000c\r\u001f"))
        assertEquals("""{"":"\u0000\b\t\n\f\r\u001f","𐀀":"supplementary"}""", RecoveryWire.canonical(obj).toString(Charsets.UTF_8))
        assertEquals("\"8000000000000000\"", RecoveryWire.canonical(RecoveryWire.real(-0.0)).toString(Charsets.UTF_8))
        assertEquals("\"9007199254740993\"", RecoveryWire.canonical(RecoveryWire.id(9007199254740993L)).toString(Charsets.UTF_8))
        assertEquals("\"-9223372036854775808\"", RecoveryWire.canonical(RecoveryWire.longString(Long.MIN_VALUE)).toString(Charsets.UTF_8))
    }

    @Test fun appVersionBlankMatchesPythonV1Whitespace() {
        val p = synthetic()
        val whitespace = (0x0009..0x000D).toList() + (0x001C..0x001F).toList() +
            listOf(0x0020, 0x0085, 0x00A0, 0x1680) + (0x2000..0x200A).toList() +
            listOf(0x2028, 0x2029, 0x202F, 0x205F, 0x3000)
        for (value in listOf("", "\u0085", "\u001c\u0085\u3000") +
                whitespace.map { it.toChar().toString() }) {
            assertThrows(IllegalArgumentException::class.java) { p.copy(appVersion = value).encode() }
        }
        // Mixed nonspace is accepted and retained exactly, never trimmed.
        val mixed = "\u0085synthetic\u001c"
        val encoded = p.copy(appVersion = mixed).encode().toString(Charsets.UTF_8)
        assertTrue(encoded.contains("\"app_version\":\"\u0085synthetic\\u001c\""))
        assertTrue(p.copy(appVersion = "\u200b").encode().isNotEmpty())
    }

    @Test fun rejectsMalformedTypedValuesAndBounds() {
        assertThrows(IllegalArgumentException::class.java) {
            RecoveryWire.obj("a" to RecoveryWire.nil(), "a" to RecoveryWire.int(1))
        }
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { RecoveryWire.real(bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { RecoveryWire.id(0) }
        assertThrows(IllegalArgumentException::class.java) { RecoveryWire.text("\uD800") }
        assertThrows(IllegalArgumentException::class.java) { RecoveryWire.text("\uDC00") }
        assertThrows(IllegalArgumentException::class.java) {
            RecoveryWire.text("é".repeat(RecoveryWire.MAX_TEXT_BYTES))
        }
        var nested: RecoveryWire = RecoveryWire.nil()
        repeat(RecoveryWire.MAX_DEPTH + 1) { nested = RecoveryWire.array(listOf(nested)) }
        assertThrows(IllegalArgumentException::class.java) { RecoveryWire.canonical(nested) }
        assertThrows(IllegalArgumentException::class.java) {
            RecoveryWire.canonical(RecoveryWire.text("abcd"), maxBytes = 4)
        }
    }

    @Test fun rejectsStructuralErrorsButPreservesLegacyAdvisoryRefs() {
        val p = synthetic()
        assertArrayEquals(p.encode(), p.copy().encode()) // fixture has stale category refs
        val bad = listOf(
            p.copy(items = p.items + p.items.first()),
            p.copy(sequences = p.sequences.copy(item = 1)),
            p.copy(categories = p.categories.map { if (it.id == 3L) it.copy(parentId = 99L) else it }),
            p.copy(categories = p.categories.map { if (it.id == 1L) it.copy(parentId = 3L) else it }),
            p.copy(records = p.records.map { if (it.id == 21L) it.copy(itemId = 999L) else it }),
            p.copy(records = p.records.map { if (it.id == 21L) it.copy(revertedBy = 24L) else it }),
            p.copy(records = p.records.map { if (it.id == 22L) it.copy(revertedBy = 21L) else it }),
            p.copy(rules = p.rules + p.rules.first().copy(id = 30L)),
            p.copy(barcodes = p.barcodes + p.barcodes.first().copy(id = 40L)),
            p.copy(memos = p.memos + p.memos.first())
        )
        bad.forEach { assertThrows(IllegalArgumentException::class.java) { it.encode() } }
    }
}
