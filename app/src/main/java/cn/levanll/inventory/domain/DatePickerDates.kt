package cn.levanll.inventory.domain

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

/** Material3 takes UTC midnight for the local civil date displayed by the app. */
internal fun localDateToPickerMillis(
    localMillis: Long,
    localZone: TimeZone = TimeZone.getDefault()
): Long = moveCalendarDate(localMillis, localZone, TimeZone.getTimeZone("UTC"))

/** Keep the selected civil date, storing it at the start of that day locally. */
internal fun pickerMillisToLocalDate(
    pickerMillis: Long,
    localZone: TimeZone = TimeZone.getDefault()
): Long = moveCalendarDate(pickerMillis, TimeZone.getTimeZone("UTC"), localZone)

private fun moveCalendarDate(millis: Long, from: TimeZone, to: TimeZone): Long {
    val source = GregorianCalendar(from).apply { timeInMillis = millis }
    return GregorianCalendar(to).apply {
        clear()
        set(Calendar.ERA, source.get(Calendar.ERA))
        set(source.get(Calendar.YEAR), source.get(Calendar.MONTH), source.get(Calendar.DAY_OF_MONTH))
    }.timeInMillis
}
