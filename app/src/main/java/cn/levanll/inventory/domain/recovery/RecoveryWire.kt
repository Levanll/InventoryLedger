package cn.levanll.inventory.domain.recovery

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * Offline v1 canonical JSON writer. Deliberately no parser, Android or Room access.
 * Construct objects from explicit pairs, never an already-collapsed JSON map.
 */
internal sealed class RecoveryWire {
    private class Text(val value: String) : RecoveryWire()
    private class Integer(val value: Int) : RecoveryWire()
    private class BooleanValue(val value: Boolean) : RecoveryWire()
    private object NullValue : RecoveryWire()
    private class ArrayValue(val values: List<RecoveryWire>) : RecoveryWire()
    private class ObjectValue(val fields: List<Pair<String, RecoveryWire>>) : RecoveryWire()

    companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
        const val MAX_TEXT_BYTES = 65_536
        const val MAX_DEPTH = 12

        fun text(value: String): RecoveryWire {
            checkedUtf8(value)
            return Text(value)
        }

        fun int(value: Int): RecoveryWire = Integer(value)
        fun bool(value: Boolean): RecoveryWire = BooleanValue(value)
        fun nil(): RecoveryWire = NullValue
        fun longString(value: Long): RecoveryWire = text(value.toString())
        fun id(value: Long): RecoveryWire {
            require(value > 0) { "id" }
            return longString(value)
        }

        fun real(value: Double): RecoveryWire {
            require(value.isFinite()) { "real_finite" }
            return text(java.lang.Long.toHexString(java.lang.Double.doubleToRawLongBits(value))
                .padStart(16, '0'))
        }

        fun array(values: List<RecoveryWire>): RecoveryWire = ArrayValue(values.toList())

        fun obj(vararg fields: Pair<String, RecoveryWire>): RecoveryWire {
            val seen = HashSet<String>()
            for ((key, _) in fields) {
                checkedUtf8(key)
                require(seen.add(key)) { "duplicate_key" }
            }
            return ObjectValue(fields.toList().sortedWith(Comparator { a, b ->
                compareCodePoints(a.first, b.first)
            }))
        }

        // Java/Kotlin String.compareTo orders UTF-16 code units, not scalar values.
        internal fun compareCodePoints(a: String, b: String): Int {
            var i = 0
            var j = 0
            while (i < a.length && j < b.length) {
                val x = Character.codePointAt(a, i)
                val y = Character.codePointAt(b, j)
                if (x != y) return x.compareTo(y)
                i += Character.charCount(x)
                j += Character.charCount(y)
            }
            return (a.length - i).compareTo(b.length - j)
        }

        private fun checkedUtf8(s: String): ByteArray {
            // UTF-8 encoding alone can replace an unpaired surrogate. Reject first.
            require(s.length <= MAX_TEXT_BYTES) { "text_limit" }
            var i = 0
            while (i < s.length) {
                val ch = s[i]
                if (Character.isHighSurrogate(ch)) {
                    require(i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) { "utf8" }
                    i += 2
                } else {
                    require(!Character.isLowSurrogate(ch)) { "utf8" }
                    i += 1
                }
            }
            val bytes = s.toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_TEXT_BYTES) { "text_limit" }
            return bytes
        }

        private fun quoted(s: String): String = buildString {
            append('"')
            for (ch in s) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\t' -> append("\\t")
                    '\n' -> append("\\n")
                    '\u000c' -> append("\\f")
                    '\r' -> append("\\r")
                    else -> if (ch.code < 32) {
                        append("\\u")
                        append(ch.code.toString(16).padStart(4, '0'))
                    } else append(ch)
                }
            }
            append('"')
        }

        fun canonical(value: RecoveryWire, maxBytes: Int = MAX_BYTES): ByteArray {
            require(maxBytes in 1..MAX_BYTES) { "byte_limit" }
            val out = ByteArrayOutputStream()
            fun emit(s: String) {
                val b = s.toByteArray(Charsets.UTF_8)
                require(b.size <= maxBytes - out.size()) { "byte_limit" }
                out.write(b)
            }
            fun write(v: RecoveryWire, depth: Int) {
                when (v) {
                    is Text -> emit(quoted(v.value))
                    is Integer -> emit(v.value.toString())
                    is BooleanValue -> emit(if (v.value) "true" else "false")
                    NullValue -> emit("null")
                    is ArrayValue -> {
                        require(depth < MAX_DEPTH) { "depth_limit" }
                        emit("[")
                        v.values.forEachIndexed { index, child ->
                            if (index != 0) emit(",")
                            write(child, depth + 1)
                        }
                        emit("]")
                    }
                    is ObjectValue -> {
                        require(depth < MAX_DEPTH) { "depth_limit" }
                        emit("{")
                        v.fields.forEachIndexed { index, field ->
                            if (index != 0) emit(",")
                            emit(quoted(field.first))
                            emit(":")
                            write(field.second, depth + 1)
                        }
                        emit("}")
                    }
                }
            }
            write(value, 0)
            return out.toByteArray()
        }

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                (it.toInt() and 255).toString(16).padStart(2, '0')
            }

        fun envelope(payload: RecoveryWire): ByteArray {
            require(payload is ObjectValue) { "payload" }
            val digest = sha256(canonical(payload))
            return canonical(obj("payload" to payload, "sha256" to text(digest)))
        }
    }
}
