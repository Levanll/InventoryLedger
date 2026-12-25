package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.REMOVED_ITEM_FIELD_BYTES
import cn.levanll.inventory.domain.RemovedItemRow
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Collections
import java.util.Locale
import java.util.TimeZone

internal const val REMOVED_DETAIL_CHUNK_SCALARS = 8
internal const val REMOVED_DETAIL_MAX_CHUNKS = 1024
private const val REMOVED_ORDINARY_MAX_SCALARS = 64

/** Defensive exact UTF-8 bound for externally constructed typed results. */
internal fun removedPresentationValid(value: String): Boolean {
    if (value.length > REMOVED_ITEM_FIELD_BYTES) return false
    return try {
        Charsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .encode(CharBuffer.wrap(value)).remaining() <= REMOVED_ITEM_FIELD_BYTES
    } catch (_: CharacterCodingException) {
        false
    }
}

/** Conservative readable subset. Other valid scalars are displayed as ASCII
 * escapes plus canonical U+ tokens; no raw bidi controls or invisible marks.
 * This is NOT a Unicode confusable/security validation.
 */
private fun readableScalar(cp: Int): Boolean =
    (cp in 0x21..0x7e && cp != 0x5c) ||
        (cp != 0x115f && cp != 0x1160 && cp != 0x3164 && cp != 0xffa0 &&
            Character.isLetterOrDigit(cp) &&
            Character.getDirectionality(cp) == Character.DIRECTIONALITY_LEFT_TO_RIGHT)

private fun ordinaryField(value: String): Boolean {
    var previousSpace = false
    var offset = 0
    while (offset < value.length) {
        val cp = value.codePointAt(offset)
        val width = Character.charCount(cp)
        if (cp == 0x20) {
            if (offset == 0 || offset + width == value.length || previousSpace) return false
            previousSpace = true
        } else {
            if (!readableScalar(cp)) return false
            previousSpace = false
        }
        offset += width
    }
    return true
}

/** This returned projection, not a separately recalculated raw string, is the
 * only ordinary-list text the UI may render. Empty is exact, not a placeholder.
 */
internal data class RemovedOrdinaryPreview(val name: String, val spec: String)

internal fun removedOrdinaryPreview(row: RemovedItemRow): RemovedOrdinaryPreview? {
    if (!removedPresentationValid(row.name) || !removedPresentationValid(row.spec)) return null
    val count = row.name.codePointCount(0, row.name.length) + row.spec.codePointCount(0, row.spec.length)
    if (count > REMOVED_ORDINARY_MAX_SCALARS || !ordinaryField(row.name) || !ordinaryField(row.spec)) return null
    return RemovedOrdinaryPreview(row.name, row.spec)
}

internal enum class RemovedDetailField { NAME, SPEC }

internal data class RemovedDetailChunk(
    val field: RemovedDetailField,
    val index: Int,
    val total: Int,
    val escaped: String,
    val codePoints: String
) {
    val key: String get() = "${this.field.name}.$index"
}

internal data class RemovedDetailPresentation(
    val nameEmpty: Boolean,
    val specEmpty: Boolean,
    val chunks: List<RemovedDetailChunk>
)

private fun hexScalar(cp: Int): String = cp.toString(16).uppercase(Locale.ROOT).padStart(4, '0')

private fun escapedScalar(cp: Int): String = when {
    cp == 0x5c -> "\\\\"
    readableScalar(cp) -> String(Character.toChars(cp))
    else -> "\\u{${hexScalar(cp)}}"
}

/** Only one selected row, no graph-wide flattened fragments. Every scalar is
 * independently represented by canonical ASCII U+ notation. Whitespace,
 * controls, formatting, combining/variation marks and backslash are visible
 * escapes. No normalization or grapheme continuity claim across chunks.
 */
internal fun removedDetailPresentation(row: RemovedItemRow): RemovedDetailPresentation? {
    if (!removedPresentationValid(row.name) || !removedPresentationValid(row.spec)) return null
    val chunks = ArrayList<RemovedDetailChunk>()
    for ((field, value) in listOf(RemovedDetailField.NAME to row.name, RemovedDetailField.SPEC to row.spec)) {
        val scalars = value.codePointCount(0, value.length)
        val total = (scalars + REMOVED_DETAIL_CHUNK_SCALARS - 1) / REMOVED_DETAIL_CHUNK_SCALARS
        var offset = 0
        for (index in 1..total) {
            val display = StringBuilder()
            val exact = ArrayList<String>(REMOVED_DETAIL_CHUNK_SCALARS)
            while (offset < value.length && exact.size < REMOVED_DETAIL_CHUNK_SCALARS) {
                val cp = value.codePointAt(offset)
                display.append(escapedScalar(cp))
                exact += "U+${hexScalar(cp)}"
                offset += Character.charCount(cp)
            }
            chunks += RemovedDetailChunk(field, index, total, display.toString(), exact.joinToString(" "))
        }
        if (offset != value.length) return null
    }
    if (chunks.size > REMOVED_DETAIL_MAX_CHUNKS) return null
    return RemovedDetailPresentation(row.name.isEmpty(), row.spec.isEmpty(),
        Collections.unmodifiableList(ArrayList(chunks)))
}

internal data class RemovedTimePresentation(
    val exactEpochMillis: String,
    val localWithOffset: String?
)

/** Always preserve the signed raw timestamp; existing formatter only if exact
 * local representation is supported. Caller captures its zone for the result.
 */
internal fun removedTimePresentation(value: Long, zone: TimeZone): RemovedTimePresentation {
    val local = formatJournalTime(value, zone) as? JournalTimeText.Local
    return RemovedTimePresentation(value.toString(), local?.value)
}
