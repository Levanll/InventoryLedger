package cn.levanll.inventory.domain

import java.util.GregorianCalendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class DatePickerDatesTest {
    private fun zone(id: String) = TimeZone.getTimeZone(id)

    private fun millis(year: Int, month: Int, day: Int, hour: Int, zoneId: String): Long =
        GregorianCalendar(zone(zoneId)).apply {
            clear()
            set(year, month - 1, day, hour, 0)
        }.timeInMillis

    @Test
    fun selectingUtcDateStoresSameCivilDayWestOfUtc() {
        val picker = millis(2026, 12, 31, 0, "UTC")
        assertEquals(millis(2026, 12, 31, 0, "America/Los_Angeles"),
            pickerMillisToLocalDate(picker, zone("America/Los_Angeles")))
    }

    @Test
    fun reopeningLocalDateHighlightsSameCivilDayEastOfUtc() {
        val stored = millis(2027, 1, 1, 0, "Asia/Taipei")
        assertEquals(millis(2027, 1, 1, 0, "UTC"),
            localDateToPickerMillis(stored, zone("Asia/Taipei")))
    }

    @Test
    fun utcRoundTripNormalizesToMidnightWithoutMovingDate() {
        val midday = millis(2024, 2, 29, 12, "UTC")
        val picker = localDateToPickerMillis(midday, zone("UTC"))
        assertEquals(millis(2024, 2, 29, 0, "UTC"), picker)
        assertEquals(picker, pickerMillisToLocalDate(picker, zone("UTC")))
    }

    @Test
    fun localDateRoundTripsOnBothSidesOfDstChanges() {
        val zoneId = "America/New_York"
        for ((month, day) in listOf(3 to 8, 3 to 9, 11 to 1, 11 to 2)) {
            val midday = millis(2026, month, day, 12, zoneId)
            val utcMidnight = millis(2026, month, day, 0, "UTC")
            val localMidnight = millis(2026, month, day, 0, zoneId)
            assertEquals(utcMidnight, localDateToPickerMillis(midday, zone(zoneId)))
            val selected = pickerMillisToLocalDate(utcMidnight, zone(zoneId))
            assertEquals(localMidnight, selected)
            assertEquals(utcMidnight, localDateToPickerMillis(selected, zone(zoneId)))
        }
    }
}
