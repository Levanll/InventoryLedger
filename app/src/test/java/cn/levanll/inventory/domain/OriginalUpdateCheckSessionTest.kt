package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class OriginalUpdateCheckSessionTest {
    private val p = OriginalUpdateCheckPolicy
    private val auto = OriginalUpdateCheckPolicy.Trigger.AUTO
    private val manual = OriginalUpdateCheckPolicy.Trigger.MANUAL
    private val latest = OriginalUpdateCheckSession.RequestBoundary.LATEST
    private val descriptor = OriginalUpdateCheckSession.RequestBoundary.DESCRIPTOR
    private val cdn = OriginalUpdateCheckSession.RequestBoundary.DESCRIPTOR_CDN
    private val day = p.INTERVAL_MS

    private fun allowed(last: Long? = null): Map<String, Any?> =
        if (last == null) mapOf(p.ENABLED to true)
        else mapOf(p.ENABLED to true, p.LAST_CHECK to last)
    private fun reserve(s: OriginalUpdateCheckSession, raw: Map<String, Any?>, now: Long, trigger: OriginalUpdateCheckPolicy.Trigger) =
        (s.begin(raw, now, trigger) as OriginalUpdateCheckSession.Start.Reserve).reservation
    private fun candidate() = OriginalUpdateTrust.Candidate(
        OriginalUpdateTrust.Descriptor("1.4.5", 11, "12".repeat(20), "InventoryLedger-1.4.5.apk", 12345, "ab".repeat(32)),
        "https://github.com/Levanll/InventoryLedger/releases/download/v1.4.5/InventoryLedger-1.4.5.apk"
    )

    @Test fun exactTriStateAndWrongTypesNeverGrantManualOrAuto() {
        val s = OriginalUpdateCheckSession()
        for (trigger in listOf(auto, manual)) {
            assertEquals(OriginalUpdateCheckSession.Start.Refused(OriginalUpdateCheckPolicy.Denial.CONSENT_MISSING),
                s.begin(emptyMap(), day, trigger))
            assertEquals(OriginalUpdateCheckSession.Start.Refused(OriginalUpdateCheckPolicy.Denial.CONSENT_DENIED),
                s.begin(mapOf(p.ENABLED to false), day, trigger))
            for (wrong in listOf(null, "true", "false", 1, 0L)) {
                assertEquals(OriginalUpdateCheckSession.Start.Refused(OriginalUpdateCheckPolicy.Denial.INVALID_PREFERENCES),
                    s.begin(mapOf(p.ENABLED to wrong), day, trigger))
            }
            for (wrong in listOf(null, "0", 0, -1L, 1.0)) {
                assertEquals(OriginalUpdateCheckSession.Start.Refused(OriginalUpdateCheckPolicy.Denial.INVALID_PREFERENCES),
                    s.begin(mapOf(p.ENABLED to true, p.LAST_CHECK to wrong), day, trigger))
            }
            assertEquals(OriginalUpdateCheckSession.Start.Refused(OriginalUpdateCheckPolicy.Denial.INVALID_CLOCK),
                s.begin(allowed(), 0, trigger))
        }
    }

    @Test fun strictAutoPeriodAndClockBackwardsManualNeverDecreasesTimestamp() {
        val s = OriginalUpdateCheckSession()
        val last = 100L
        assertEquals(OriginalUpdateCheckSession.Start.Refused(OriginalUpdateCheckPolicy.Denial.THROTTLED),
            s.begin(allowed(last), last + day - 1, auto))
        assertEquals(OriginalUpdateCheckSession.Start.Refused(OriginalUpdateCheckPolicy.Denial.THROTTLED),
            s.begin(allowed(Long.MAX_VALUE), 1, auto))
        val boundary = reserve(s, allowed(last), last + day, auto)
        assertEquals(last, boundary.previousLast)
        assertEquals(last + day, boundary.writeLast)
        assertTrue(s.cancel(boundary.ticket))
        val backwards = reserve(s, allowed(Long.MAX_VALUE), 1, manual)
        assertEquals(Long.MAX_VALUE, backwards.writeLast)
        assertTrue(s.cancel(backwards.ticket))
        val missing = reserve(s, allowed(), 1, auto)
        assertNull(missing.previousLast)
        assertEquals(1L, missing.writeLast)
    }

    @Test fun persistenceAcknowledgementMustMatchFreshExactTimestampBeforeAnyRequest() {
        val s = OriginalUpdateCheckSession()
        val original = allowed()
        val r = reserve(s, original, day, auto)
        assertEquals(OriginalUpdateCheckSession.Start.Refused(OriginalUpdateCheckPolicy.Denial.BUSY),
            s.begin(original, day, manual))
        // Cannot authorize even if a caller claims a matching value, until ack.
        assertFalse(s.authorize(r.ticket, latest, allowed(day)))
        assertFalse(s.acknowledge(r.ticket, false, allowed(day)))
        assertFalse(s.authorize(r.ticket, latest, allowed(day)))
        assertEquals(OriginalUpdateCheckSession.Completion.Detached, s.finish(r.ticket, candidate(), allowed(day)))
        assertEquals(original, allowed()) // pure gate never writes caller preferences
        val r2 = reserve(s, allowed(), day + 1, manual)
        assertFalse(s.acknowledge(r2.ticket, true, allowed(day)))
        assertFalse(s.authorize(r2.ticket, latest, allowed(day + 1)))
        val r3 = reserve(s, allowed(), day + 2, manual)
        assertTrue(s.acknowledge(r3.ticket, true, allowed(day + 2)))
        assertFalse(s.acknowledge(r3.ticket, true, allowed(day + 2)))
        assertTrue(s.authorize(r3.ticket, latest, allowed(day + 2)))
    }

    @Test fun oneBoundaryEachOnlyInOrderAndNoCandidateFromLatestAlone() {
        val s = OriginalUpdateCheckSession()
        val r = reserve(s, allowed(), day, auto)
        val fresh = allowed(day)
        assertTrue(s.acknowledge(r.ticket, true, fresh))
        assertFalse(s.authorize(r.ticket, cdn, fresh))
        assertFalse(s.authorize(r.ticket, descriptor, fresh))
        assertTrue(s.authorize(r.ticket, latest, fresh))
        assertFalse(s.authorize(r.ticket, latest, fresh))
        assertEquals(OriginalUpdateCheckSession.Completion.NoVerifiedUpdate, s.finish(r.ticket, candidate(), fresh))
        assertEquals(OriginalUpdateCheckSession.Completion.Detached, s.finish(r.ticket, candidate(), fresh))
        val r2 = reserve(s, fresh, day + 1, manual)
        val f2 = allowed(day + 1)
        assertTrue(s.acknowledge(r2.ticket, true, f2))
        assertTrue(s.authorize(r2.ticket, latest, f2))
        assertFalse(s.authorize(r2.ticket, cdn, f2))
        assertTrue(s.authorize(r2.ticket, descriptor, f2))
        assertFalse(s.authorize(r2.ticket, descriptor, f2))
        assertTrue(s.authorize(r2.ticket, cdn, f2))
        assertFalse(s.authorize(r2.ticket, cdn, f2))
        assertEquals(OriginalUpdateCheckSession.Completion.Verified(candidate()), s.finish(r2.ticket, candidate(), f2))
    }

    @Test fun revocationDetachesOldTicketBeforeNewOwnerAndNoStalePublication() {
        val s = OriginalUpdateCheckSession()
        val a = reserve(s, allowed(), day, auto)
        assertTrue(s.acknowledge(a.ticket, true, allowed(day)))
        assertTrue(s.authorize(a.ticket, latest, allowed(day)))
        val denied = mapOf(p.ENABLED to false, p.LAST_CHECK to day)
        assertSame(a.ticket, s.preferencesChanged(denied))
        assertFalse(s.authorize(a.ticket, descriptor, denied))
        assertEquals(OriginalUpdateCheckSession.Completion.Detached, s.finish(a.ticket, candidate(), denied))
        val b = reserve(s, allowed(day), day + 1, manual)
        assertNotSame(a.ticket, b.ticket)
        assertFalse(s.cancel(a.ticket))
        assertFalse(s.acknowledge(a.ticket, true, allowed(day)))
        assertTrue(s.acknowledge(b.ticket, true, allowed(day + 1)))
        assertTrue(s.authorize(b.ticket, latest, allowed(day + 1)))
        assertTrue(s.authorize(b.ticket, descriptor, allowed(day + 1)))
        assertEquals(OriginalUpdateCheckSession.Completion.Detached, s.finish(a.ticket, candidate(), allowed(day + 1)))
        assertEquals(OriginalUpdateCheckSession.Completion.Verified(candidate()),
            s.finish(b.ticket, candidate(), allowed(day + 1)))
    }

    @Test fun everyBoundaryAndFinishRechecksConsentAndReservationWithoutObserver() {
        val s = OriginalUpdateCheckSession()
        for (invalid in listOf(
            emptyMap(), mapOf(p.ENABLED to false, p.LAST_CHECK to day),
            mapOf(p.ENABLED to true, p.LAST_CHECK to "bad"), allowed(day + 1)
        )) {
            val r = reserve(s, allowed(), day, manual)
            assertTrue(s.acknowledge(r.ticket, true, allowed(day)))
            assertTrue(s.authorize(r.ticket, latest, allowed(day)))
            assertFalse(s.authorize(r.ticket, descriptor, invalid))
            assertEquals(OriginalUpdateCheckSession.Completion.Detached, s.finish(r.ticket, candidate(), allowed(day)))
        }
        val r = reserve(s, allowed(), day, manual)
        assertTrue(s.acknowledge(r.ticket, true, allowed(day)))
        assertTrue(s.authorize(r.ticket, latest, allowed(day)))
        assertTrue(s.authorize(r.ticket, descriptor, allowed(day)))
        assertEquals(OriginalUpdateCheckSession.Completion.Detached, s.finish(r.ticket, candidate(), mapOf(p.ENABLED to false)))
        assertEquals(OriginalUpdateCheckSession.Completion.Detached, s.finish(r.ticket, candidate(), allowed(day)))
    }

    @Test fun preferenceChangeDuringReservationDisposalAndCancelledOperationStayDetached() {
        val s = OriginalUpdateCheckSession()
        val a = reserve(s, allowed(), day, auto)
        assertNull(s.preferencesChanged(allowed())) // before CAS
        assertNull(s.preferencesChanged(allowed(day))) // exact committed CAS before ack
        assertSame(a.ticket, s.preferencesChanged(mapOf(p.ENABLED to false)))
        assertFalse(s.acknowledge(a.ticket, true, allowed(day)))
        val b = reserve(s, allowed(day), day + 1, manual)
        assertTrue(s.cancel(b.ticket)) // caller owns actual operation cancellation
        assertFalse(s.acknowledge(b.ticket, true, allowed(day + 1)))
        val c = reserve(s, allowed(day), day + 2, manual)
        assertSame(c.ticket, s.dispose())
        assertFalse(s.acknowledge(c.ticket, true, allowed(day + 2)))
        assertEquals(OriginalUpdateCheckSession.Start.Refused(OriginalUpdateCheckPolicy.Denial.DISPOSED),
            s.begin(allowed(), day + 3, manual))
    }

    @Test fun failedAttemptRemainsThrottledUntilExplicitManualOrExactBoundary() {
        val s = OriginalUpdateCheckSession()
        val a = reserve(s, allowed(), day, auto)
        val fresh = allowed(day)
        assertTrue(s.acknowledge(a.ticket, true, fresh))
        assertTrue(s.authorize(a.ticket, latest, fresh))
        assertEquals(OriginalUpdateCheckSession.Completion.NoVerifiedUpdate, s.finish(a.ticket, null, fresh))
        assertEquals(OriginalUpdateCheckSession.Start.Refused(OriginalUpdateCheckPolicy.Denial.THROTTLED),
            s.begin(fresh, day + 1, auto))
        val manualRetry = reserve(s, fresh, day + 1, manual)
        assertTrue(s.cancel(manualRetry.ticket))
        assertEquals(day + day, reserve(s, fresh, day + day, auto).writeLast)
    }

}
