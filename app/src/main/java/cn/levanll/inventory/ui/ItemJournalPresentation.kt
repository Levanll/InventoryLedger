package cn.levanll.inventory.ui

import androidx.compose.runtime.mutableStateOf
import cn.levanll.inventory.domain.JournalNumber
import cn.levanll.inventory.domain.JournalKind
import cn.levanll.inventory.domain.JournalRow
import cn.levanll.inventory.domain.JournalWindow
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

/** Exact observed integer or shortest round-trip finite binary64; no units or math. */
internal fun formatJournalNumber(value: JournalNumber): String = when (value) {
    is JournalNumber.Integer -> value.value.toString()
    is JournalNumber.Real -> Double.fromBits(value.bits).toString()
}

internal sealed interface JournalTimeText {
    data class Local(val value: String) : JournalTimeText
    data class RawEpochMillis(val value: String) : JournalTimeText
}

/** MinSdk24-safe, captured zone and unambiguous fixed format; extreme epochs stay raw. */
internal fun formatJournalTime(createdAt: Long, zone: TimeZone): JournalTimeText {
    if (createdAt !in 0L..253402300799999L || zone.getOffset(createdAt) % 60_000 != 0)
        return JournalTimeText.RawEpochMillis(createdAt.toString())
    val date = Date(createdAt)
    val calendar = GregorianCalendar(zone, Locale.ROOT).apply { time = date }
    if (calendar.get(Calendar.ERA) != GregorianCalendar.AD ||
        calendar.get(Calendar.YEAR) !in 1970..9999) {
        return JournalTimeText.RawEpochMillis(createdAt.toString())
    }
    // Explicit offset and milliseconds. No timestamp inference from record id.
    val formatted = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.ROOT).apply {
        timeZone = zone
    }.format(date)
    return JournalTimeText.Local(formatted)
}

/** A view of a single already-read journal window; never a database query. */
internal enum class JournalMovementFilter(val kind: JournalKind?, val tag: String) {
    ALL(null, "all"),
    INBOUND(JournalKind.IN, "inbound"),
    OUTBOUND(JournalKind.OUT, "outbound"),
    ADJUSTMENT(JournalKind.ADJUST, "adjustment"),
    UNKNOWN(JournalKind.UNKNOWN, "unknown")
}

/** Transient selection owned by one remembered journal presentation.
 * A callback closes over this holder, never any newer dialog or controller. */
internal class JournalFilterSelectionOwner {
    private val selected = mutableStateOf(JournalMovementFilter.ALL)
    val value: JournalMovementFilter get() = selected.value

    fun onClick(filter: JournalMovementFilter): () -> Unit = {
        selected.value = filter
    }
}

internal data class FilteredJournalWindow(val rows: List<JournalRow>, val loadedCount: Int)

/** Preserve the exact immutable row instances and the reader's original order.
 * Denominator is the loaded window only, never a total history estimate. */
internal fun filterJournalWindow(window: JournalWindow, filter: JournalMovementFilter): FilteredJournalWindow {
    val kind = filter.kind
    val visible = if (kind == null) window.rows else window.rows.filter { it.kind == kind }
    return FilteredJournalWindow(visible, window.rows.size)
}
