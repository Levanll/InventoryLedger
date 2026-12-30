package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.JournalNumber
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
