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
}
