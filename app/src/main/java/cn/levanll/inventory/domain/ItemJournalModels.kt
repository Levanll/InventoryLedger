package cn.levanll.inventory.domain

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Collections

internal const val ITEM_JOURNAL_LIMIT = 50
internal const val ITEM_JOURNAL_READ_LIMIT = ITEM_JOURNAL_LIMIT + 1
internal const val ITEM_JOURNAL_IDENTITY_BYTES = 4096
internal const val ITEM_JOURNAL_UNIT_BYTES = 128
internal const val ITEM_JOURNAL_KIND_BYTES = 32
internal const val ITEM_JOURNAL_REASON_BYTES = 64

/** Observed SQLite result type/value, not physical encoding or historical unit. */
internal sealed interface JournalNumber {
    data class Integer(val value: Long) : JournalNumber
    data class Real(val bits: Long) : JournalNumber {
        init { require(Double.fromBits(bits).isFinite()) }
    }
}

internal fun journalReal(value: Double): JournalNumber.Real? =
    if (value.isFinite()) JournalNumber.Real(value.toRawBits()) else null

/** Exact known tokens only. Unknown valid tokens are not returned as arbitrary text. */
internal enum class JournalKind { IN, OUT, ADJUST, UNKNOWN }
internal enum class JournalReason { NONE, MANUAL, COUNT, REVERT, UNKNOWN }

internal fun journalKind(value: String): JournalKind = when (value) {
    RecType.IN -> JournalKind.IN
    RecType.OUT -> JournalKind.OUT
    RecType.ADJUST -> JournalKind.ADJUST
    else -> JournalKind.UNKNOWN
}

internal fun journalReason(value: String?): JournalReason = when (value) {
    null -> JournalReason.NONE
    "MANUAL" -> JournalReason.MANUAL
    PhysicalCountAudit.REASON -> JournalReason.COUNT
    "REVERT" -> JournalReason.REVERT
    else -> JournalReason.UNKNOWN
}

/** Only current identity and recorded quantity. No historical name/unit snapshot exists. */
internal data class JournalCurrentItem(
    val id: Long, val name: String, val spec: String, val unit: String,
    val quantity: JournalNumber
)

/** Numbers are independent stored observations. No reconstructed balance, unit or audit inference. */
internal data class JournalRow(
    val id: Long, val itemId: Long, val createdAt: Long,
    val kind: JournalKind, val reason: JournalReason,
    val delta: JournalNumber, val before: JournalNumber, val after: JournalNumber,
    /** A recorded reference only; not checked, linked, or interpreted as successful undo. */
    val recordedReversalReferenceId: Long?
)

internal data class JournalWindow(
    val rows: List<JournalRow>,
    val hasOlderMatchingRecordObserved: Boolean
)

internal sealed interface ItemJournalObservation {
    data class Ready(val currentItem: JournalCurrentItem, val window: JournalWindow) : ItemJournalObservation
    data object InvalidTarget : ItemJournalObservation
    data object MissingItem : ItemJournalObservation
    data object DeletedItem : ItemJournalObservation
    data object Unsupported : ItemJournalObservation
    data object ReadFailed : ItemJournalObservation
}

/** Strict UTF-8 of a previously SQL-bounded token/identity field. Empty is valid. */
internal fun journalDecodedText(bytes: ByteArray, limit: Int): String? {
    if (limit < 0 || bytes.size > limit) return null
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString().takeUnless { '\u0000' in it }
    } catch (_: CharacterCodingException) {
        null
    }
}

/** Validate all observed rows, including any lookahead. Never reorder or infer links. */
internal fun journalWindow(itemId: Long, observed: List<JournalRow>): JournalWindow? {
    if (itemId <= 0 || observed.size > ITEM_JOURNAL_READ_LIMIT) return null
    val ids = HashSet<Long>()
    var previous: JournalRow? = null
    for (row in observed) {
        if (row.id <= 0 || row.itemId != itemId || !ids.add(row.id) ||
            (row.recordedReversalReferenceId != null && row.recordedReversalReferenceId <= 0)) return null
        previous?.let { prior ->
            if (row.createdAt > prior.createdAt || (row.createdAt == prior.createdAt && row.id >= prior.id)) return null
        }
        previous = row
    }
    return JournalWindow(
        Collections.unmodifiableList(ArrayList(observed.take(ITEM_JOURNAL_LIMIT))),
        observed.size == ITEM_JOURNAL_READ_LIMIT
    )
}
