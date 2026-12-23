package cn.levanll.inventory.domain.recovery

import org.junit.Assert.*
import org.junit.Test

class RecoverySnapshotDecoderV1Test {
    // Exact checked-in Python all-six-table fixture, without its final LF.
    // Synthetic data only; expected canonical payload SHA256 11a8498e...aff.
    private val fixture = """{"payload":{"app_version":"synthetic","counts":{"barcode_memo":1,"category":3,"category_rule":1,"form_memo":4,"item":2,"stock_record":4},"created_at":"1760000000000","format":"inventoryledger.logical-recovery","format_version":1,"room_schema":4,"sequences":{"barcode_memo":"41","category":"77","category_rule":"31","item":"9007199254740994","stock_record":"24"},"tables":{"barcode_memo":[{"barcode":"QA0001","brand":null,"category_id":"77","hit_count":1,"id":"41","name":"Synthetic 茶","source":"local","spec":"100 g","updated_at":"1760000000000"}],"category":[{"created_at":"1760000000000","depth":1,"icon":null,"id":"1","name":"Synthetic root","parent_id":null,"sort":100,"source":"user"},{"created_at":"1760000000000","depth":1,"icon":null,"id":"2","name":"Synthetic root","parent_id":null,"sort":100,"source":"user"},{"created_at":"1760000000000","depth":2,"icon":null,"id":"3","name":"Synthetic sub","parent_id":"1","sort":100,"source":"user"}],"category_rule":[{"category_id":"77","hit_count":1,"id":"31","source":"learned","token":"qa","updated_at":"1760000000000","weight":"3ff0000000000000"}],"form_memo":[{"key":"last_category_id","updated_at":"1760000000000","value":"77"},{"key":"seed_version","updated_at":"1760000000000","value":"2"},{"key":"","updated_at":"1760000000000","value":"\u0000\b\t\n\f\r\u001f\\\""},{"key":"𐀀","updated_at":"1760000000000","value":"Synthetic supplementary key"}],"item":[{"barcode":"QA0001","category_id":"3","created_at":"1760000000000","deleted_at":null,"expiry_enabled":false,"id":"11","image_uri":null,"low_threshold":"8000000000000000","name":"Synthetic 茶","note":"Synthetic only\n备注","production_date":null,"quantity":"4004000000000000","shelf_life_days":null,"spec":"100 g","unit":"g","updated_at":"1760000000000"},{"barcode":"QA0001","category_id":"77","created_at":"1760000000000","deleted_at":"1760000000000","expiry_enabled":false,"id":"9007199254740993","image_uri":"content://synthetic/opaque","low_threshold":"8000000000000000","name":"Synthetic 茶","note":"Synthetic only\n备注","production_date":null,"quantity":"0000000000000000","shelf_life_days":null,"spec":"100 g","unit":"g","updated_at":"1760000000000"}],"stock_record":[{"after_qty":"3ff0000000000000","batch_id":null,"before_qty":"0000000000000000","created_at":"1760000000000","delta":"3ff0000000000000","id":"21","item_id":"11","note":"Synthetic record","reason":null,"reverted_by":"22","type":"IN"},{"after_qty":"0000000000000000","batch_id":null,"before_qty":"3ff0000000000000","created_at":"1760000000000","delta":"bff0000000000000","id":"22","item_id":"11","note":"Synthetic record","reason":"REVERT","reverted_by":null,"type":"OUT"},{"after_qty":"4004000000000000","batch_id":null,"before_qty":"0000000000000000","created_at":"1760000000000","delta":"4004000000000000","id":"23","item_id":"11","note":"Synthetic record","reason":null,"reverted_by":null,"type":"ADJUST"},{"after_qty":"3ff0000000000000","batch_id":null,"before_qty":"0000000000000000","created_at":"1760000000000","delta":"3ff0000000000000","id":"24","item_id":"9007199254740993","note":"Synthetic record","reason":null,"reverted_by":null,"type":"IN"}]}},"sha256":"11a8498ea9f168285bde42f80c6a2a33353936f3db198f4dd733dc9782a65aff"}"""
    private val payload = fixture.substringAfter("{\"payload\":").substringBeforeLast(",\"sha256\":")
    private val digest = "11a8498ea9f168285bde42f80c6a2a33353936f3db198f4dd733dc9782a65aff"

    private fun decode(s: String) = RecoverySnapshotDecoderV1.decode(s.toByteArray(Charsets.UTF_8))
    private fun rehash(p: String): String =
        "{\"payload\":$p,\"sha256\":\"${RecoveryWire.sha256(p.toByteArray(Charsets.UTF_8))}\"}"

    private fun mutate(target: String, replacement: String): String {
        assertTrue("fixture target missing", payload.contains(target))
        return payload.replaceFirst(target, replacement)
    }

    private fun reject(code: String, raw: ByteArray) {
        try {
            RecoverySnapshotDecoderV1.decode(raw)
            fail("invalid synthetic document accepted: $code")
        } catch (e: IllegalArgumentException) {
            assertEquals(code, e.message)
        }
    }
    private fun reject(code: String, raw: String) = reject(code, raw.toByteArray(Charsets.UTF_8))

    private fun empty() = RecoverySnapshotV1(0, "synthetic", RecoverySequences(0, 0, 0, 0, 0),
        emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())

    @Test fun pythonFixtureDecodesAndReencodesExactlyWithRawBitsAndUnicode() {
        val value = decode(fixture)
        assertArrayEquals(fixture.toByteArray(Charsets.UTF_8), value.encode())
        assertEquals(digest, RecoveryWire.sha256(RecoveryWire.canonical(value.payload())))
        assertEquals(3, value.categories.size)
        assertEquals(2, value.items.size)
        assertEquals(4, value.records.size)
        assertEquals(1, value.rules.size)
        assertEquals(4, value.memos.size)
        assertEquals(1, value.barcodes.size)
        assertEquals(9007199254740993L, value.items.last().id)
        assertEquals(9007199254740994L, value.sequences.item)
        assertEquals(Long.MIN_VALUE, java.lang.Double.doubleToRawLongBits(value.items.first().lowThreshold))
        assertEquals("\uE000", value.memos[2].key)
        assertEquals("\uD800\uDC00", value.memos[3].key)
        assertEquals("\u0000\b\t\n\u000c\r\u001f\\\"", value.memos[2].value)
    }

    @Test fun formattingAndEscapedKeysAndSurrogatePairCanonicalizeWithoutDataLoss() {
        val modified = payload.replace("\"app_version\"", "\"\\u0061pp_version\"")
            .replace("\uD800\uDC00", "\\uD800\\uDC00")
            .replace("\"format_version\":1", "\"format_version\" : 1")
        val differentOrder = " { \t\"sha256\" : \"$digest\",\n \"payload\" : $modified }\r\n"
        assertArrayEquals(fixture.toByteArray(Charsets.UTF_8), decode(differentOrder).encode())
        val zero = empty().encode().toString(Charsets.UTF_8)
        val negativeZeroToken = zero.replaceFirst("\"category\":0", "\"category\":-0")
        assertArrayEquals(zero.toByteArray(Charsets.UTF_8), decode(negativeZeroToken).encode())
    }

    @Test fun rejectsDecodedDuplicateKeysIncludingNullValuesAndUnknownFields() {
        reject("duplicate_key", rehash(mutate("\"app_version\":\"synthetic\"", "\"app_version\":\"synthetic\",\"\\u0061pp_version\":\"synthetic\"")))
        reject("duplicate_key", rehash(mutate("\"brand\":null", "\"brand\":null,\"brand\":null")))
        reject("fields", rehash(mutate("\"app_version\":\"synthetic\"", "\"extra\":0,\"app_version\":\"synthetic\"")))
        reject("fields", rehash(mutate("\"brand\":null,", "")))
        reject("duplicate_key", fixture.replaceFirst("\"sha256\":", "\"payload\":$payload,\"sha256\":"))
    }

    @Test fun rejectsNonIntegralTokensLeadingZerosBooleansAndIntegerOverflow() {
        for ((text, code) in listOf("1.0" to "json_number", "1e0" to "json_number",
            "01" to "json_number", "+1" to "int", "true" to "int",
            "2147483648" to "int", "123456789012345678901" to "json_int_limit")) {
            reject(code, rehash(mutate("\"format_version\":1", "\"format_version\":$text")))
        }
        reject("version", rehash(mutate("\"format_version\":1", "\"format_version\":2")))
        reject("schema", rehash(mutate("\"room_schema\":4", "\"room_schema\":5")))
        reject("format", rehash(mutate("inventoryledger.logical-recovery", "not-recovery")))
        reject("bool", rehash(mutate("\"expiry_enabled\":false", "\"expiry_enabled\":0")))
    }

    @Test fun rejectsNoncanonicalLongStringsAndOutOfRangeIds() {
        for (value in listOf("-0", "01", "+1", " 1", "1 ", "1e2", "\u0661")) {
            reject("long", rehash(mutate("\"created_at\":\"1760000000000\"", "\"created_at\":\"$value\"")))
        }
        reject("long_range", rehash(mutate("\"created_at\":\"1760000000000\"", "\"created_at\":\"9223372036854775808\"")))
        reject("long", rehash(mutate("\"created_at\":\"1760000000000\"", "\"created_at\":\"-92233720368547758080\"")))
        reject("id", rehash(mutate("\"id\":\"41\"", "\"id\":\"0\"")))
        val value = empty().copy(createdAt = Long.MIN_VALUE)
        assertEquals(Long.MIN_VALUE, RecoverySnapshotDecoderV1.decode(value.encode()).createdAt)
    }

    @Test fun rejectsNonfiniteOrNoncanonicalBinary64AndPreservesSubnormal() {
        for (bits in listOf("7ff0000000000000", "fff0000000000000", "7ff8000000000001")) {
            reject("real_finite", rehash(mutate("8000000000000000", bits)))
        }
        for (bits in listOf("3FF0000000000000", "0", "0x8000000000000000")) {
            reject("real", rehash(mutate("8000000000000000", bits)))
        }
        val original = decode(fixture)
        val value = original.copy(items = original.items.map { it.copy(quantity = Double.MIN_VALUE) })
        assertEquals(1L, java.lang.Double.doubleToRawLongBits(RecoverySnapshotDecoderV1.decode(value.encode()).items[0].quantity))
    }

    @Test fun rejectsWrongDeclaredCountAndUnorderedOrDuplicatePrimaryBeforeReencoding() {
        reject("row_count", rehash(mutate("\"category\":3", "\"category\":2")))
        val first = """{"created_at":"1760000000000","depth":1,"icon":null,"id":"1","name":"Synthetic root","parent_id":null,"sort":100,"source":"user"}"""
        val second = first.replace("\"id\":\"1\"", "\"id\":\"2\"")
        reject("row_order", rehash(mutate("$first,$second", "$second,$first")))
        reject("duplicate_primary", rehash(mutate("$first,$second", "$first,$first")))
        val memoOne = """{"key":"\uE000","updated_at":"1760000000000","value":"\u0000\b\t\n\f\r\u001f\\\""}"""
            .replace("\\uE000", "\uE000")
        val memoTwo = """{"key":"\uD800\uDC00","updated_at":"1760000000000","value":"Synthetic supplementary key"}"""
            .replace("\\uD800\\uDC00", "\uD800\uDC00")
        reject("row_order", rehash(mutate("$memoOne,$memoTwo", "$memoTwo,$memoOne")))
    }

    @Test fun digestCorrectMalformedRelationshipsStillReject() {
        reject("missing_category_parent", rehash(mutate("\"parent_id\":\"1\"", "\"parent_id\":\"999\"")))
        reject("category_cycle", rehash(mutate("\"parent_id\":\"1\"", "\"parent_id\":\"3\"")))
        reject("bad_revert_link", rehash(mutate("\"reverted_by\":\"22\"", "\"reverted_by\":\"24\"")))
        reject("missing_record_item", rehash(mutate("\"item_id\":\"11\"", "\"item_id\":\"999\"")))
        reject("record_type", rehash(mutate("\"type\":\"IN\"", "\"type\":\"unknown\"")))
        reject("sequence", rehash(mutate("\"item\":\"9007199254740994\"", "\"item\":\"5\"")))
        reject("app_version", rehash(mutate("\"app_version\":\"synthetic\"", "\"app_version\":\"\\u0085\"")))
    }

    @Test fun rejectsMalformedEncodingAndJsonFramingWithFixedCodes() {
        reject("utf8", byteArrayOf(0xC0.toByte(), 0xAF.toByte()))
        reject("utf8", byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()))
        reject("utf8", rehash(mutate("Synthetic supplementary key", "\\ud800")))
        reject("utf8", rehash(mutate("Synthetic supplementary key", "\\udc00")))
        reject("json", rehash(mutate("Synthetic supplementary key", "\\u12x4")))
        reject("json", rehash(mutate("Synthetic supplementary key", "bad\u0000control")))
        reject("json", "\uFEFF$fixture")
        reject("json", "$fixture{}")
        reject("json", "$fixture\u00A0")
        reject("json", fixture.dropLast(1))
        reject("json", fixture.replaceFirst("\"brand\":null", "\"brand\":null,"))
        reject("digest", fixture.replaceFirst("Synthetic root", "changed without digest"))
        reject("digest_shape", fixture.replace(digest, digest.uppercase()))
    }

    @Test fun boundsUtf8TextAndInputBytesBeforeLargeMaterialization() {
        val exact = empty().copy(appVersion = "é".repeat(RecoveryWire.MAX_TEXT_BYTES / 2))
        assertEquals(exact.appVersion, RecoverySnapshotDecoderV1.decode(exact.encode()).appVersion)
        reject("text_limit", rehash(mutate("\"app_version\":\"synthetic\"", "\"app_version\":\"${"é".repeat(RecoveryWire.MAX_TEXT_BYTES / 2 + 1)}\"")))
        reject("text_limit", rehash(mutate("\"app_version\":\"synthetic\"", "\"app_version\":\"${"x".repeat(RecoveryWire.MAX_TEXT_BYTES + 1)}\"")))
        reject("byte_limit", byteArrayOf())
        reject("byte_limit", ByteArray(RecoveryWire.MAX_BYTES + 1))
        val padded = ByteArray(RecoveryWire.MAX_BYTES) { 32 }
        fixture.toByteArray(Charsets.UTF_8).copyInto(padded)
        assertArrayEquals(fixture.toByteArray(Charsets.UTF_8), RecoverySnapshotDecoderV1.decode(padded).encode())
    }

    @Test fun boundsAggregateRowsBeforeTypedValidationOrDigest() {
        val zero = empty().encode().toString(Charsets.UTF_8)
        val zeroPayload = zero.substringAfter("{\"payload\":").substringBeforeLast(",\"sha256\":")
        val oversizedRows = buildString {
            append('[')
            for (i in 0..100_000) {
                if (i > 0) append(',')
                append("{\"key\":\"")
                append(i.toString().padStart(6, '0'))
                append("\",\"updated_at\":\"0\",\"value\":\"\"}")
            }
            append(']')
        }
        val raw = rehash(zeroPayload.replace("\"form_memo\":[]", "\"form_memo\":$oversizedRows"))
        assertTrue(raw.toByteArray(Charsets.UTF_8).size < RecoveryWire.MAX_BYTES)
        reject("rows_limit", raw)
    }
}
