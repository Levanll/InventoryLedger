package cn.levanll.inventory.domain.recovery

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Strict offline reader for the v1 logical contract. No Android, file, Room,
 * preferences, or restore access. A valid document is NOT safe to restore.
 * Errors expose only fixed codes, never source text, keys, or field contents.
 */
internal object RecoverySnapshotDecoderV1 {
    private const val MAX_ROWS = 100_000
    private val tables = setOf("category", "item", "stock_record", "category_rule", "form_memo", "barcode_memo")
    private val autoTables = tables - "form_memo"
    private val payloadKeys = setOf("format", "format_version", "room_schema", "created_at",
        "app_version", "counts", "sequences", "tables")
    private val longPattern = Regex("0|-?[1-9][0-9]*")
    private val realPattern = Regex("[0-9a-f]{16}")
    private val digestPattern = Regex("[0-9a-f]{64}")

    private fun checkData(ok: Boolean, code: String) {
        require(ok) { code }
    }

    /**
     * Strict decoding and canonical digest comparison. The input is in-memory,
     * bounded to 8 MiB; the caller must not mutate it concurrently. No generic
     * JSON object tree is built: each fixed-shape row is decoded and discarded
     * into a typed row before proceeding. Only six bounded lists survive.
     */
    fun decode(raw: ByteArray): RecoverySnapshotV1 {
        checkData(raw.isNotEmpty() && raw.size <= RecoveryWire.MAX_BYTES, "byte_limit")
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw)).toString()
        } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("utf8")
        }
        checkData(text.firstOrNull() != '\uFEFF', "json")
        return Reader(text).envelope()
    }

    private enum class Kind { TEXT, ID, LONG, INT, REAL, BOOL, TEXT_NULL, ID_NULL, LONG_NULL, INT_NULL }

    // Fixed shape and primitive types from scripts/inventory_recovery_contract.py.
    private val category = mapOf(
        "id" to Kind.ID, "name" to Kind.TEXT, "parent_id" to Kind.ID_NULL,
        "depth" to Kind.INT, "source" to Kind.TEXT, "icon" to Kind.TEXT_NULL,
        "sort" to Kind.INT, "created_at" to Kind.LONG)
    private val item = mapOf(
        "id" to Kind.ID, "name" to Kind.TEXT, "spec" to Kind.TEXT, "unit" to Kind.TEXT,
        "barcode" to Kind.TEXT_NULL, "category_id" to Kind.ID_NULL, "quantity" to Kind.REAL,
        "low_threshold" to Kind.REAL, "image_uri" to Kind.TEXT_NULL, "note" to Kind.TEXT_NULL,
        "expiry_enabled" to Kind.BOOL, "production_date" to Kind.LONG_NULL,
        "shelf_life_days" to Kind.INT_NULL, "created_at" to Kind.LONG, "updated_at" to Kind.LONG,
        "deleted_at" to Kind.LONG_NULL)
    private val record = mapOf(
        "id" to Kind.ID, "item_id" to Kind.ID, "type" to Kind.TEXT, "delta" to Kind.REAL,
        "before_qty" to Kind.REAL, "after_qty" to Kind.REAL, "batch_id" to Kind.TEXT_NULL,
        "reason" to Kind.TEXT_NULL, "note" to Kind.TEXT_NULL, "reverted_by" to Kind.ID_NULL,
        "created_at" to Kind.LONG)
    private val rule = mapOf(
        "id" to Kind.ID, "token" to Kind.TEXT, "category_id" to Kind.ID, "weight" to Kind.REAL,
        "source" to Kind.TEXT, "hit_count" to Kind.INT, "updated_at" to Kind.LONG)
    private val memo = mapOf("key" to Kind.TEXT, "value" to Kind.TEXT, "updated_at" to Kind.LONG)
    private val barcode = mapOf(
        "id" to Kind.ID, "barcode" to Kind.TEXT, "name" to Kind.TEXT, "brand" to Kind.TEXT_NULL,
        "spec" to Kind.TEXT_NULL, "category_id" to Kind.ID_NULL, "hit_count" to Kind.INT,
        "source" to Kind.TEXT, "updated_at" to Kind.LONG)

    // Map is constrained to the exact shape and Kind before these casts.
    private class Row(private val fields: Map<String, Any?>) {
        fun text(key: String): String = fields.getValue(key) as String
        fun textOrNull(key: String): String? = fields.getValue(key) as String?
        fun long(key: String): Long = fields.getValue(key) as Long
        fun longOrNull(key: String): Long? = fields.getValue(key) as Long?
        fun int(key: String): Int = fields.getValue(key) as Int
        fun intOrNull(key: String): Int? = fields.getValue(key) as Int?
        fun real(key: String): Double = fields.getValue(key) as Double
        fun bool(key: String): Boolean = fields.getValue(key) as Boolean
    }

    private data class TableRows(
        val categories: List<RecoveryCategoryRow>, val items: List<RecoveryItemRow>,
        val records: List<RecoveryStockRecordRow>, val rules: List<RecoveryCategoryRuleRow>,
        val memos: List<RecoveryFormMemoRow>, val barcodes: List<RecoveryBarcodeMemoRow>
    ) {
        fun counts() = mapOf("category" to categories.size, "item" to items.size,
            "stock_record" to records.size, "category_rule" to rules.size,
            "form_memo" to memos.size, "barcode_memo" to barcodes.size)
    }

    private class Reader(private val text: String) {
        private var p = 0
        private var depth = 0
        private var totalRows = 0

        private fun whitespace() {
            while (p < text.length && text[p] in " \t\r\n") p++
        }
        private fun peek(): Char? {
            whitespace()
            return text.getOrNull(p)
        }
        private fun take(ch: Char): Boolean {
            if (peek() != ch) return false
            p++
            return true
        }
        private fun expect(ch: Char) {
            checkData(take(ch), "json")
        }
        private fun enter(ch: Char) {
            expect(ch)
            depth++
            checkData(depth <= RecoveryWire.MAX_DEPTH, "depth_limit")
        }
        private fun leave() {
            depth--
        }

        private fun literal(value: String) {
            whitespace()
            checkData(text.startsWith(value, p), "json")
            p += value.length
        }

        private fun hex(ch: Char): Int = when (ch) {
            in '0'..'9' -> ch - '0'
            in 'a'..'f' -> ch - 'a' + 10
            in 'A'..'F' -> ch - 'A' + 10
            else -> throw IllegalArgumentException("json")
        }

        private fun string(): String {
            expect('"')
            val result = StringBuilder()
            while (p < text.length) {
                val ch = text[p++]
                if (ch == '"') {
                    val value = result.toString()
                    // Validate surrogate pairing explicitly (JSON escapes can introduce
                    // unpaired UTF-16 after strict UTF-8 decoding). No replacement.
                    var i = 0
                    var utf8 = 0
                    while (i < value.length) {
                        val c = value[i++]
                        utf8 += when {
                            Character.isHighSurrogate(c) -> {
                                checkData(i < value.length && Character.isLowSurrogate(value[i]), "utf8")
                                i++
                                4
                            }
                            Character.isLowSurrogate(c) -> throw IllegalArgumentException("utf8")
                            c.code <= 0x7f -> 1
                            c.code <= 0x7ff -> 2
                            else -> 3
                        }
                        checkData(utf8 <= RecoveryWire.MAX_TEXT_BYTES, "text_limit")
                    }
                    return value
                }
                if (ch != '\\') {
                    checkData(ch.code >= 0x20, "json")
                    result.append(ch)
                } else {
                    checkData(p < text.length, "json")
                    when (val esc = text[p++]) {
                        '"', '\\', '/' -> result.append(esc)
                        'b' -> result.append('\b')
                        'f' -> result.append('\u000c')
                        'n' -> result.append('\n')
                        'r' -> result.append('\r')
                        't' -> result.append('\t')
                        'u' -> {
                            checkData(text.length - p >= 4, "json")
                            var code = 0
                            repeat(4) { code = code * 16 + hex(text[p++]) }
                            result.append(code.toChar())
                        }
                        else -> throw IllegalArgumentException("json")
                    }
                }
                // UTF-16 length cannot exceed the actual valid UTF-8 byte count.
                // Check while building, then perform exact UTF-8 accounting.
                checkData(result.length <= RecoveryWire.MAX_TEXT_BYTES, "text_limit")
            }
            throw IllegalArgumentException("json")
        }

        private fun integer(): Int {
            whitespace()
            val start = p
            if (text.getOrNull(p) == '-') p++
            val first = text.getOrNull(p)
            checkData(first != null && first in '0'..'9', "int")
            if (first == '0') {
                p++
                checkData(text.getOrNull(p)?.let { it in '0'..'9' } != true, "json_number")
            } else {
                while (text.getOrNull(p)?.let { it in '0'..'9' } == true) {
                    p++
                    checkData(p - start <= 20, "json_int_limit")
                }
            }
            val next = text.getOrNull(p)
            checkData(next != '.' && next != 'e' && next != 'E', "json_number")
            // JSON number -0 is accepted by the normative reader and canonicalizes to 0.
            return text.substring(start, p).toIntOrNull() ?: throw IllegalArgumentException("int")
        }

        private fun long(): Long {
            val s = string()
            checkData(s.length <= 20 && longPattern.matches(s), "long")
            return s.toLongOrNull() ?: throw IllegalArgumentException("long_range")
        }

        private fun id(): Long = long().also { checkData(it > 0, "id") }

        private fun real(): Double {
            val s = string()
            checkData(realPattern.matches(s), "real")
            // Exact binary64 raw bits, including -0 and all finite subnormal values.
            // parseUnsignedLong is unavailable on some min-SDK devices: accumulate
            // 16 nibbles using signed Long wrap semantics, no platform-specific call.
            var bits = 0L
            for (ch in s) bits = (bits shl 4) or hex(ch).toLong()
            return java.lang.Double.longBitsToDouble(bits).also {
                checkData(it.isFinite(), "real_finite")
            }
        }

        private fun bool(): Boolean = when (peek()) {
            't' -> { literal("true"); true }
            'f' -> { literal("false"); false }
            else -> throw IllegalArgumentException("bool")
        }

        private fun <T> nullable(read: () -> T): T? =
            if (peek() == 'n') { literal("null"); null } else read()

        private fun <T> obj(keys: Set<String>, field: (String) -> T): Map<String, T> {
            enter('{')
            val out = LinkedHashMap<String, T>(keys.size)
            if (!take('}')) {
                do {
                    val key = string()
                    checkData(key in keys, "fields")
                    checkData(!out.containsKey(key), "duplicate_key")
                    expect(':')
                    out[key] = field(key)
                } while (take(','))
                expect('}')
            }
            leave()
            checkData(out.size == keys.size, "fields")
            return out
        }

        private fun row(schema: Map<String, Kind>): Row = Row(obj(schema.keys) { key ->
            when (schema.getValue(key)) {
                Kind.TEXT -> string()
                Kind.ID -> id()
                Kind.LONG -> long()
                Kind.INT -> integer()
                Kind.REAL -> real()
                Kind.BOOL -> bool()
                Kind.TEXT_NULL -> nullable(::string)
                Kind.ID_NULL -> nullable(::id)
                Kind.LONG_NULL -> nullable(::long)
                Kind.INT_NULL -> nullable(::integer)
            }
        })

        private fun <T, K> rows(read: () -> T, key: (T) -> K, compare: (K, K) -> Int): List<T> {
            enter('[')
            val out = ArrayList<T>()
            if (!take(']')) {
                do {
                    totalRows++
                    checkData(totalRows <= MAX_ROWS, "rows_limit")
                    val next = read()
                    if (out.isNotEmpty()) {
                        val order = compare(key(out.last()), key(next))
                        checkData(order != 0, "duplicate_primary")
                        checkData(order < 0, "row_order")
                    }
                    out.add(next)
                } while (take(','))
                expect(']')
            }
            leave()
            return out
        }

        private fun <T> idRows(read: () -> T, key: (T) -> Long): List<T> =
            rows(read, key) { a, b -> a.compareTo(b) }

        private fun categoryRow(): RecoveryCategoryRow {
            val r = row(category)
            return RecoveryCategoryRow(r.long("id"), r.text("name"), r.longOrNull("parent_id"),
                r.int("depth"), r.text("source"), r.textOrNull("icon"), r.int("sort"), r.long("created_at"))
        }

        private fun itemRow(): RecoveryItemRow {
            val r = row(item)
            return RecoveryItemRow(r.long("id"), r.text("name"), r.text("spec"), r.text("unit"),
                r.textOrNull("barcode"), r.longOrNull("category_id"), r.real("quantity"),
                r.real("low_threshold"), r.textOrNull("image_uri"), r.textOrNull("note"),
                r.bool("expiry_enabled"), r.longOrNull("production_date"), r.intOrNull("shelf_life_days"),
                r.long("created_at"), r.long("updated_at"), r.longOrNull("deleted_at"))
        }

        private fun recordRow(): RecoveryStockRecordRow {
            val r = row(record)
            return RecoveryStockRecordRow(r.long("id"), r.long("item_id"), r.text("type"), r.real("delta"),
                r.real("before_qty"), r.real("after_qty"), r.textOrNull("batch_id"), r.textOrNull("reason"),
                r.textOrNull("note"), r.longOrNull("reverted_by"), r.long("created_at"))
        }

        private fun ruleRow(): RecoveryCategoryRuleRow {
            val r = row(rule)
            return RecoveryCategoryRuleRow(r.long("id"), r.text("token"), r.long("category_id"),
                r.real("weight"), r.text("source"), r.int("hit_count"), r.long("updated_at"))
        }

        private fun memoRow(): RecoveryFormMemoRow {
            val r = row(memo)
            return RecoveryFormMemoRow(r.text("key"), r.text("value"), r.long("updated_at"))
        }

        private fun barcodeRow(): RecoveryBarcodeMemoRow {
            val r = row(barcode)
            return RecoveryBarcodeMemoRow(r.long("id"), r.text("barcode"), r.text("name"), r.textOrNull("brand"),
                r.textOrNull("spec"), r.longOrNull("category_id"), r.int("hit_count"), r.text("source"),
                r.long("updated_at"))
        }

        private fun tableRows(): TableRows {
            var c: List<RecoveryCategoryRow>? = null
            var i: List<RecoveryItemRow>? = null
            var r: List<RecoveryStockRecordRow>? = null
            var cr: List<RecoveryCategoryRuleRow>? = null
            var fm: List<RecoveryFormMemoRow>? = null
            var bm: List<RecoveryBarcodeMemoRow>? = null
            // Object order is insignificant; each array's original order is enforced.
            obj<Unit>(tables) { key ->
                when (key) {
                    "category" -> c = idRows(::categoryRow) { it.id }
                    "item" -> i = idRows(::itemRow) { it.id }
                    "stock_record" -> r = idRows(::recordRow) { it.id }
                    "category_rule" -> cr = idRows(::ruleRow) { it.id }
                    "form_memo" -> fm = rows(::memoRow, { it.key }, { a, b -> RecoveryWire.compareCodePoints(a, b) })
                    "barcode_memo" -> bm = idRows(::barcodeRow) { it.id }
                    else -> throw IllegalArgumentException("fields")
                }
            }
            return TableRows(requireNotNull(c), requireNotNull(i), requireNotNull(r),
                requireNotNull(cr), requireNotNull(fm), requireNotNull(bm))
        }

        private fun sequences(): RecoverySequences {
            val s = obj(autoTables) { long() }
            return RecoverySequences(s.getValue("category"), s.getValue("item"), s.getValue("stock_record"),
                s.getValue("category_rule"), s.getValue("barcode_memo"))
        }

        private fun payload(): RecoverySnapshotV1 {
            var created: Long? = null
            var version: String? = null
            var seq: RecoverySequences? = null
            var counts: Map<String, Int>? = null
            var rows: TableRows? = null
            obj<Unit>(payloadKeys) { key ->
                when (key) {
                    "format" -> checkData(string() == "inventoryledger.logical-recovery", "format")
                    "format_version" -> checkData(integer() == 1, "version")
                    "room_schema" -> checkData(integer() == 4, "schema")
                    "created_at" -> created = long()
                    "app_version" -> version = string()
                    "counts" -> counts = obj(tables) { integer() }
                    "sequences" -> seq = sequences()
                    "tables" -> rows = tableRows()
                    else -> throw IllegalArgumentException("fields")
                }
            }
            val t = requireNotNull(rows)
            checkData(counts == t.counts(), "row_count")
            return RecoverySnapshotV1(requireNotNull(created), requireNotNull(version), requireNotNull(seq),
                t.categories, t.items, t.records, t.rules, t.memos, t.barcodes)
        }

        fun envelope(): RecoverySnapshotV1 {
            var snapshot: RecoverySnapshotV1? = null
            var digest: String? = null
            obj<Unit>(setOf("payload", "sha256")) { key ->
                when (key) {
                    "payload" -> snapshot = payload()
                    "sha256" -> digest = string().also { checkData(digestPattern.matches(it), "digest_shape") }
                    else -> throw IllegalArgumentException("fields")
                }
            }
            whitespace()
            checkData(p == text.length && depth == 0, "json")
            val value = requireNotNull(snapshot)
            // Existing typed validator enforces all relational/primitive constraints.
            // Reader checks row order and declared counts before writer canonicalizes.
            val actual = RecoveryWire.sha256(RecoveryWire.canonical(value.payload()))
            checkData(actual == digest, "digest")
            return value
        }
    }
}
