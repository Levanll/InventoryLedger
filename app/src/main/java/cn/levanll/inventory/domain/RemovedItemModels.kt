package cn.levanll.inventory.domain

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Collections

internal const val REMOVED_ITEM_LIMIT = 50
internal const val REMOVED_ITEM_READ_LIMIT = REMOVED_ITEM_LIMIT + 1
internal const val REMOVED_ITEM_FIELD_BYTES = 4096
internal const val REMOVED_ITEM_TOTAL_TEXT_BYTES =
    REMOVED_ITEM_READ_LIMIT * 2 * REMOVED_ITEM_FIELD_BYTES

/** Owned raw fields from the bounded SQL projection, not historical identity at removal. */
internal data class ObservedRemovedItem(
    val id: Long,
    val nameUtf8: ByteArray,
    val specUtf8: ByteArray,
    val deletedAtMillis: Long
)

/** Current retained row fields only. No quantity, prior event, actor, or restore inference. */
internal data class RemovedItemRow(
    val id: Long,
    val name: String,
    val spec: String,
    val deletedAtMillis: Long
)

/** Latest observed prefix; lookahead confirms an extra matching row, not a total. */
internal data class RemovedItemWindow(
    val rows: List<RemovedItemRow>,
    val hasMoreMatchingRowsObserved: Boolean
)

internal sealed interface RemovedItemObservation {
    data class Ready(val window: RemovedItemWindow) : RemovedItemObservation
    data object Unsupported : RemovedItemObservation
    data object ReadFailed : RemovedItemObservation
}

/** Exact valid UTF-8, including empty, whitespace and control code points.
 * No trim, normalization or replacement; UI presentation is a later concern.
 */
internal fun removedItemDecodedText(raw: ByteArray): String? {
    if (raw.size > REMOVED_ITEM_FIELD_BYTES) return null
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(raw)).toString()
    } catch (_: CharacterCodingException) {
        null
    }
}

/** Validate the entire returned SQL prefix including the 51st row.
 * No reordering, silent dropping, validation of unseen older rows or live-total claim.
 */
internal fun removedItemWindow(observed: List<ObservedRemovedItem>): RemovedItemWindow? {
    if (observed.size > REMOVED_ITEM_READ_LIMIT) return null
    val ids = HashSet<Long>()
    val rows = ArrayList<RemovedItemRow>(observed.size)
    var previous: ObservedRemovedItem? = null
    var totalBytes = 0
    for (row in observed) {
        if (row.id <= 0 || !ids.add(row.id)) return null
        previous?.let { prior ->
            if (row.deletedAtMillis > prior.deletedAtMillis ||
                (row.deletedAtMillis == prior.deletedAtMillis && row.id >= prior.id)) return null
        }
        previous = row
        if (row.nameUtf8.size > REMOVED_ITEM_FIELD_BYTES ||
            row.specUtf8.size > REMOVED_ITEM_FIELD_BYTES) return null
        val bytes = row.nameUtf8.size + row.specUtf8.size
        if (bytes > REMOVED_ITEM_TOTAL_TEXT_BYTES - totalBytes) return null
        totalBytes += bytes
        val name = removedItemDecodedText(row.nameUtf8) ?: return null
        val spec = removedItemDecodedText(row.specUtf8) ?: return null
        rows += RemovedItemRow(row.id, name, spec, row.deletedAtMillis)
    }
    return RemovedItemWindow(
        Collections.unmodifiableList(ArrayList(rows.take(REMOVED_ITEM_LIMIT))),
        observed.size == REMOVED_ITEM_READ_LIMIT
    )
}
