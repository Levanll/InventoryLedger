package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.RemovedItemRow
import org.junit.Assert.*
import org.junit.Test
import java.util.SimpleTimeZone
import java.util.TimeZone

class RemovedItemReviewPresentationTest {
    private fun row(name: String, spec: String = "") = RemovedItemRow(1, name, spec, 0)

    @Test fun ordinaryPreviewUsesSameBoundedSafeProjectionAndEmptyIsExact() {
        assertEquals(RemovedOrdinaryPreview("QA 苹果", "500g"), removedOrdinaryPreview(row("QA 苹果", "500g")))
        assertEquals(RemovedOrdinaryPreview("", ""), removedOrdinaryPreview(row("")))
        assertNotNull(removedOrdinaryPreview(row("A".repeat(64))))
        assertNull(removedOrdinaryPreview(row("A".repeat(64), "B")))
        for (value in listOf(" ", " A", "A ", "A  B", "A\u0000", "A\u202e", "A\u0301", "A\\B",
            "A\u200d", "\u115f", "\u1160", "\u3164", "\uffa0", "שלום", "😀", "A\nB")) {
            assertNull(removedOrdinaryPreview(row(value)))
        }
    }

    @Test fun canonicalTokensAndVisibleEscapesDistinguishWhitespaceControlsAndLiteralEscape() {
        val name = " \\u{0020}\u0000\u202e\u0301😀\r\n\u3164"
        val spec = "\u200b\u200d\ufe0f"
        val details = requireNotNull(removedDetailPresentation(row(name, spec)))
        assertFalse(details.nameEmpty)
        assertFalse(details.specEmpty)
        fun reconstructed(field: RemovedDetailField): String = buildString {
            details.chunks.filter { it.field == field }.forEach { chunk ->
                chunk.codePoints.split(" ").forEach { token ->
                    assertTrue(token.matches(Regex("U\\+[0-9A-F]{4,6}")))
                    append(String(Character.toChars(token.removePrefix("U+").toInt(16))))
                }
            }
        }
        assertEquals(name, reconstructed(RemovedDetailField.NAME))
        assertEquals(spec, reconstructed(RemovedDetailField.SPEC))
        val rendered = details.chunks.joinToString("") { it.escaped }
        assertTrue(rendered.contains("\\u{0020}"))
        assertTrue(rendered.contains("\\\\u{0020}"))
        assertTrue(rendered.contains("\\u{0000}"))
        assertTrue(rendered.contains("\\u{202E}"))
        assertTrue(rendered.contains("\\u{0301}"))
        assertTrue(rendered.contains("\\u{1F600}"))
        assertTrue(rendered.contains("\\u{3164}"))
        assertTrue(rendered.contains("\\u{200B}"))
        assertTrue(rendered.contains("\\u{200D}"))
        assertTrue(rendered.contains("\\u{FE0F}"))
        assertFalse(rendered.any { it == '\u0000' || it == '\u202e' || it == '\r' || it == '\n' || it == '\u3164' })
        assertTrue(requireNotNull(removedDetailPresentation(row("", " "))).nameEmpty)
        assertFalse(requireNotNull(removedDetailPresentation(row("", " "))).specEmpty)
    }

    @Test fun maximumTwoFieldsBoundTo1024SeparateChunksAndNeverDropScalars() {
        val a = "A\n".repeat(2048)
        val b = "\u0000".repeat(4096)
        val details = requireNotNull(removedDetailPresentation(row(a, b)))
        assertEquals(1024, details.chunks.size)
        assertEquals(details.chunks.size, details.chunks.map { it.key }.toSet().size)
        for ((field, expected) in listOf(RemovedDetailField.NAME to a, RemovedDetailField.SPEC to b)) {
            val chunks = details.chunks.filter { it.field == field }
            assertEquals((1..512).toList(), chunks.map { it.index })
            assertTrue(chunks.all { it.total == 512 && it.codePoints.split(" ").size == 8 })
            val actual = buildString {
                for (chunk in chunks) for (token in chunk.codePoints.split(" "))
                    append(String(Character.toChars(token.removePrefix("U+").toInt(16))))
            }
            assertEquals(expected, actual)
        }
        assertNull(removedDetailPresentation(row("A".repeat(4097))))
        assertNull(removedDetailPresentation(row("\ud800")))
        assertNotNull(removedDetailPresentation(row("😀".repeat(1024))))
        assertNull(removedDetailPresentation(row("😀".repeat(1024) + "A")))
    }

    @Test fun exactSignedEpochAlwaysPresentAndUnsupportedLocalTimeNeverInvented() {
        val utc = TimeZone.getTimeZone("UTC")
        assertEquals(RemovedTimePresentation("0", "1970-01-01 00:00:00.000 +0000"), removedTimePresentation(0, utc))
        for (time in listOf(Long.MIN_VALUE, -1L, Long.MAX_VALUE))
            assertEquals(RemovedTimePresentation(time.toString(), null), removedTimePresentation(time, utc))
        assertEquals(RemovedTimePresentation("0", null), removedTimePresentation(0, SimpleTimeZone(1, "QA-sub-minute")))
    }
}
