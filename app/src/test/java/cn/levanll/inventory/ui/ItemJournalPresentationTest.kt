package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.JournalNumber
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale
import java.util.SimpleTimeZone
import java.util.TimeZone

class ItemJournalPresentationTest {
    @Test fun exactIntegerAndRoundTripRealNeverRoundOrAttachUnits() {
        assertEquals("9223372036854775807", formatJournalNumber(JournalNumber.Integer(Long.MAX_VALUE)))
        assertEquals("-9223372036854775808", formatJournalNumber(JournalNumber.Integer(Long.MIN_VALUE)))
        assertEquals("9007199254740993", formatJournalNumber(JournalNumber.Integer(9007199254740993L)))
        assertEquals("-0.0", formatJournalNumber(JournalNumber.Real((-0.0).toRawBits())))
        for (value in listOf(0.125, -1.125, Double.MIN_VALUE, Double.MAX_VALUE)) {
            val text = formatJournalNumber(JournalNumber.Real(value.toRawBits()))
            assertEquals(value.toRawBits(), text.toDouble().toRawBits())
        }
    }

    @Test fun recordedLocalTimeHasMillisOffsetAndLocaleNeutralFormat() {
        val zone = TimeZone.getTimeZone("GMT+08:00")
        assertEquals(JournalTimeText.Local("1970-01-01 08:00:00.123 +0800"), formatJournalTime(123L, zone))
        assertEquals(JournalTimeText.Local("1970-01-01 00:00:00.123 +0000"),
            formatJournalTime(123L, TimeZone.getTimeZone("UTC")))
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar"))
            assertEquals(JournalTimeText.Local("1970-01-01 08:00:00.123 +0800"), formatJournalTime(123L, zone))
            assertEquals("-0.125", formatJournalNumber(JournalNumber.Real((-0.125).toRawBits())))
        } finally { Locale.setDefault(previous) }
    }

    @Test fun subMinuteZoneOffsetsKeepRawEpochInsteadOfTruncatedOffset() {
        val epoch = 1764979200123L
        for (offset in listOf(30_000, -30_000, 3_630_000)) {
            val zone = SimpleTimeZone(offset, "SyntheticSubMinute")
            assertEquals(offset, zone.getOffset(epoch))
            assertEquals(JournalTimeText.RawEpochMillis(epoch.toString()), formatJournalTime(epoch, zone))
        }
    }

    @Test fun extremeOrOutOfRangeLocalYearUsesExactRawTimestampWithoutInventingDate() {
        val zone = TimeZone.getTimeZone("GMT-08:00")
        for (raw in listOf(Long.MIN_VALUE, -1L, 0L, Long.MAX_VALUE)) {
            assertEquals(JournalTimeText.RawEpochMillis(raw.toString()), formatJournalTime(raw, zone))
        }
        val end = 253402300799999L
        assertEquals(JournalTimeText.RawEpochMillis(end.toString()),
            formatJournalTime(end, TimeZone.getTimeZone("GMT+08:00")))
    }
}
