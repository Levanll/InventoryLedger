package cn.levanll.inventory.domain

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Collections

/**
 * Pure bounded REST response decoder. No endpoint access, consent, request,
 * descriptor transport or app call site. The caller must prove the response
 * came from the fixed latest endpoint and enforce the byte cap before buffering.
 * Unknown JSON fields are parsed under the same limits and duplicate-key rules.
 */
internal object OriginalReleaseDecoder {
    const val MAX_BYTES = 256 * 1024
    private const val MAX_DEPTH = 24
    private const val MAX_VALUES = 8192
    private const val MAX_STRING = 65_536
    private const val MAX_KEY = 256
    private const val MAX_NUMBER = 128
    private val positiveInteger = Regex("[1-9][0-9]{0,18}")

    fun decode(body: ByteArray): OriginalUpdateTrust.Release? {
        if (body.size !in 1..MAX_BYTES) return null
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(body.copyOf())).toString()
        } catch (_: CharacterCodingException) { return null }
        return try {
            val root = Parser(text).document() as? Obj ?: return null
            val assets = (root.fields["assets"] as? Arr)?.values ?: return null
            if (assets.size != 2) return null
            val owned = assets.map { value ->
                val a = value as? Obj ?: return null
                OriginalUpdateTrust.Asset(
                    id = a.positive("id") ?: return null,
                    name = a.str("name") ?: return null,
                    state = a.str("state") ?: return null,
                    bytes = a.positive("size") ?: return null,
                    digest = a.str("digest") ?: return null,
                    browserDownloadUrl = a.str("browser_download_url") ?: return null
                )
            }
            OriginalUpdateTrust.Release(
                tag = root.str("tag_name") ?: return null,
                draft = root.bool("draft") ?: return null,
                prerelease = root.bool("prerelease") ?: return null,
                assets = Collections.unmodifiableList(ArrayList(owned))
            )
        } catch (_: Invalid) { null }
    }

    private sealed interface Value
    private data class Obj(val fields: Map<String, Value>) : Value {
        fun str(key: String) = (fields[key] as? Str)?.value
        fun bool(key: String) = (fields[key] as? Bool)?.value
        fun positive(key: String): Long? {
            val number = (fields[key] as? Num)?.lexeme ?: return null
            if (!positiveInteger.matches(number)) return null
            return number.toLongOrNull()?.takeIf { it > 0 }
        }
    }
    private data class Arr(val values: List<Value>) : Value
    private data class Str(val value: String) : Value
    private data class Num(val lexeme: String) : Value
    private data class Bool(val value: Boolean) : Value
    private data object Null : Value
    private class Invalid : RuntimeException()

    private class Parser(private val source: String) {
        private var at = 0
        private var values = 0
        private fun fail(): Nothing = throw Invalid()
        private fun peek(): Char? = source.getOrNull(at)
        private fun take(): Char = source.getOrNull(at++) ?: fail()
        private fun spaces() {
            while (peek() == ' ' || peek() == '\t' || peek() == '\r' || peek() == '\n') at++
        }
        private fun expect(c: Char) { if (take() != c) fail() }
        private fun consume(c: Char): Boolean = if (peek() == c) { at++; true } else false
        fun document(): Value {
            spaces()
            val root = value(1)
            spaces()
            if (at != source.length) fail()
            return root
        }
        private fun value(depth: Int): Value {
            if (depth > MAX_DEPTH || ++values > MAX_VALUES) fail()
            spaces()
            return when (peek()) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> Str(string(MAX_STRING))
                't' -> { literal("true"); Bool(true) }
                'f' -> { literal("false"); Bool(false) }
                'n' -> { literal("null"); Null }
                '-' -> number()
                else -> if (peek()?.let { it in '0'..'9' } == true) number() else fail()
            }
        }
        private fun obj(depth: Int): Obj {
            expect('{'); spaces()
            val fields = LinkedHashMap<String, Value>()
            if (consume('}')) return Obj(fields)
            while (true) {
                if (peek() != '"') fail()
                val key = string(MAX_KEY)
                if (fields.containsKey(key)) fail()
                spaces(); expect(':')
                fields[key] = value(depth + 1)
                spaces()
                if (consume('}')) return Obj(fields)
                expect(','); spaces()
            }
        }
        private fun arr(depth: Int): Arr {
            expect('['); spaces()
            val list = ArrayList<Value>()
            if (consume(']')) return Arr(list)
            while (true) {
                list.add(value(depth + 1))
                spaces()
                if (consume(']')) return Arr(list)
                expect(','); spaces()
            }
        }
        private fun literal(word: String) { for (c in word) expect(c) }
        private fun number(): Num {
            val start = at
            consume('-')
            if (!consume('0')) {
                if (peek()?.let { it in '1'..'9' } != true) fail()
                at++
                while (peek()?.let { it in '0'..'9' } == true) at++
            }
            if (consume('.')) digits()
            if (consume('e') || consume('E')) {
                if (!consume('+')) consume('-')
                digits()
            }
            if (at - start > MAX_NUMBER) fail()
            return Num(source.substring(start, at))
        }
        private fun digits() {
            val start = at
            while (peek()?.let { it in '0'..'9' } == true) at++
            if (at == start) fail()
        }
        private fun string(limit: Int): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                val c = take()
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> {
                        when (val escaped = take()) {
                            '"', '\\', '/' -> out.append(escaped)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000c')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                val first = hexChar()
                                if (first.isHighSurrogate()) {
                                    expect('\\'); expect('u')
                                    val second = hexChar()
                                    if (!second.isLowSurrogate()) fail()
                                    out.append(first).append(second)
                                } else {
                                    if (first.isLowSurrogate()) fail()
                                    out.append(first)
                                }
                            }
                            else -> fail()
                        }
                    }
                    c.code < 32 -> fail()
                    c.isHighSurrogate() -> {
                        val second = take()
                        if (!second.isLowSurrogate()) fail()
                        out.append(c).append(second)
                    }
                    c.isLowSurrogate() -> fail()
                    else -> out.append(c)
                }
                if (out.length > limit) fail()
            }
        }
        private fun hexChar(): Char {
            var result = 0
            repeat(4) {
                val c = take()
                val digit = when (c) {
                    in '0'..'9' -> c - '0'
                    in 'a'..'f' -> c - 'a' + 10
                    in 'A'..'F' -> c - 'A' + 10
                    else -> fail()
                }
                result = result * 16 + digit
            }
            return result.toChar()
        }
    }
}
