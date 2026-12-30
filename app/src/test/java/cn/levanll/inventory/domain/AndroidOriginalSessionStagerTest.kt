package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class AndroidOriginalSessionStagerTest {
    private val bytes = "synthetic session witness, not an APK".toByteArray()
    private val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private class Counted(b: ByteArray) : ByteArrayInputStream(b) {
        var observed = 0
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b,off,len).also { if (it > 0) observed += it }
    }

    @Test fun independentSessionReadbackExactShortExtraAndTampered() {
        val good = Counted(bytes)
        assertTrue(AndroidOriginalSessionStager.SessionBytes.matches(good,bytes.size.toLong(),sha) {})
        assertEquals(bytes.size,good.observed)
        val short=Counted(bytes.copyOf(bytes.size-1))
        assertFalse(AndroidOriginalSessionStager.SessionBytes.matches(short,bytes.size.toLong(),sha) {})
        val extra=Counted(bytes+ByteArray(65536))
        assertFalse(AndroidOriginalSessionStager.SessionBytes.matches(extra,bytes.size.toLong(),sha) {})
        assertEquals(bytes.size+1,extra.observed)
        val tampered=bytes.copyOf().also { it[0]=(it[0].toInt() xor 1).toByte() }
        assertFalse(AndroidOriginalSessionStager.SessionBytes.matches(Counted(tampered),bytes.size.toLong(),sha) {})
        val malformed=Counted(bytes)
        assertFalse(AndroidOriginalSessionStager.SessionBytes.matches(malformed,0,sha) {})
        assertEquals(0,malformed.observed)
    }

    @Test fun currentOwnerCancellationBeforeAndAfterEverySessionReadIsTerminal() {
        for (at in 1..2) {
            val source=Counted(bytes)
            var gates=0
            try {
                AndroidOriginalSessionStager.SessionBytes.matches(source,bytes.size.toLong(),sha) {
                    if (++gates==at) throw CancellationException("synthetic revoke")
                }
                fail("cancellation swallowed")
            } catch (_:CancellationException) { }
            assertEquals(if(at==1) 0 else bytes.size,source.observed)
        }
    }

    @Test fun abandonedSessionImmediateAndDelayedAbsenceRequireTwoConsecutiveNulls() {
        val a=AndroidOriginalSessionStager.SessionAbsence
        val absent=AndroidOriginalSessionStager.SessionAbsence.Observation.ABSENT
        val same=AndroidOriginalSessionStager.SessionAbsence.Observation.SAME
        for(sequence in listOf(listOf(absent,absent),listOf(same,same,same,absent,absent))){
            var now=0L;var reads=0;var pauses=0
            assertTrue(a.settle({sequence[reads++]},{now},{wait->
                assertEquals(50L,wait);pauses++;now+=wait}))
            assertEquals(sequence.size,reads)
            assertEquals(sequence.count{it==same},pauses)
        }
    }

    @Test fun abandonedSessionForeignReappearanceAndUnknownNeverRetryOrPass() {
        val a=AndroidOriginalSessionStager.SessionAbsence
        val absent=AndroidOriginalSessionStager.SessionAbsence.Observation.ABSENT
        val same=AndroidOriginalSessionStager.SessionAbsence.Observation.SAME
        val foreign=AndroidOriginalSessionStager.SessionAbsence.Observation.MISMATCH
        for(sequence in listOf(listOf(foreign),listOf(same,foreign),listOf(absent,same),
            listOf(absent,foreign))){
            var now=0L;var reads=0
            assertFalse(a.settle({sequence[reads++]},{now},{now+=it}))
            assertEquals(sequence.size,reads)
        }
        var reads=0
        val failure=java.io.IOException("synthetic binder observation")
        try {
            a.settle({reads++;throw failure},{0L},{fail("unexpected retry")})
            fail("query failure swallowed")
        }catch(t:java.io.IOException){assertSame(failure,t)}
        assertEquals(1,reads)
    }

    @Test fun abandonedSessionCountElapsedAndClockCapsFailClosed() {
        val a=AndroidOriginalSessionStager.SessionAbsence
        var reads=0;var pauses=0
        assertFalse(a.settle({reads++;AndroidOriginalSessionStager.SessionAbsence.Observation.SAME},{0L},{pauses++}))
        assertEquals(101,reads);assertEquals(100,pauses)
        reads=0;var now=0L
        assertFalse(a.settle({reads++;AndroidOriginalSessionStager.SessionAbsence.Observation.SAME},{now},{now+=it}))
        assertEquals(100,reads);assertEquals(5000L,now)
        // Binder observation returning after the monotonic cap is not proof.
        reads=0;now=0L
        assertFalse(a.settle({reads++;now=5000L;AndroidOriginalSessionStager.SessionAbsence.Observation.ABSENT},{now},{fail()}))
        assertEquals(1,reads)
        reads=0;now=100L
        assertFalse(a.settle({reads++;now=99L;AndroidOriginalSessionStager.SessionAbsence.Observation.ABSENT},{now},{fail()}))
        assertEquals(1,reads)
    }

    @Test fun presentWithoutCreationWitnessHoldsBeforeFurtherObservation() {
        val a=AndroidOriginalSessionStager.SessionAbsence
        var reads=0;var weakerChecks=0
        assertFalse(a.settle({reads++;a.present(false){weakerChecks++;true}},{0L},{fail("no older API polling")}))
        assertEquals(1,reads);assertEquals(0,weakerChecks)
        assertEquals(AndroidOriginalSessionStager.SessionAbsence.Observation.SAME,a.present(true){true})
        assertEquals(AndroidOriginalSessionStager.SessionAbsence.Observation.MISMATCH,a.present(true){false})
    }
}
