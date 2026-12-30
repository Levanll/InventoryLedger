package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.RemovedItemObservation
import cn.levanll.inventory.domain.RemovedItemWindow
import org.junit.Assert.*
import org.junit.Test

class RemovedSettingsAdmissionTest {
    @Test fun oldDetailAndExactPublishedParentRequiredBeforeAndAfterVisibility() {
        val ticket = Any()
        val parent = Any()
        val old = StatsDetailPhase.Closed()
        var currentTicket = ticket
        var currentParent: Any? = parent
        var currentDetail: StatsDetailPhase = old
        fun owns(visible: () -> Boolean) = ownsRemovedSettingsTransition(ticket, parent, old,
            { currentTicket }, { currentParent }, { currentDetail }, visible)
        assertTrue(owns { true })
        assertFalse(owns { false })
        assertFalse(owns { currentDetail = StatsDetailPhase.Closed(); true })
        currentDetail = old
        assertFalse(owns { currentParent = Any(); true })
        currentParent = parent
        assertFalse(owns { currentParent = null; currentTicket = Any(); currentParent = parent; true })
        assertFalse(owns { error("stale admission cannot invoke visibility") })
    }

    @Test fun equalNewObservationDoesNotAdoptOlderTimeZoneKey() {
        val a = RemovedItemObservation.Ready(RemovedItemWindow(emptyList(), false))
        val b = a.copy()
        assertEquals(a, b)
        assertNotSame(a, b)
        assertEquals(RemovedReadyZoneKey(a), RemovedReadyZoneKey(a))
        assertEquals(RemovedReadyZoneKey(a).hashCode(), RemovedReadyZoneKey(a).hashCode())
        assertNotEquals(RemovedReadyZoneKey(a), RemovedReadyZoneKey(b))
        assertNotEquals(RemovedReadyZoneKey(a), RemovedReadyZoneKey(null))
    }

    @Test fun rapidRecoveryAndRemovedReplacementRejectOldChildGateWithoutIntermediateObservation() {
        val routes = RemovedSettingsRoutes()
        val a = requireNotNull(routes.openRecovery(routes.page.value as RemovedSettingsPage.Root) { true })
        fun gateA() = routes.isCurrent(a)
        assertTrue(gateA())
        assertTrue(routes.close(a))
        val b = requireNotNull(routes.openRecovery(routes.page.value as RemovedSettingsPage.Root) { true })
        // Model skips any intermediate rendered Root. The actual Settings
        // callsite keys each child by this exact route identity.
        assertNotSame(a, b)
        assertFalse(gateA())
        assertFalse(routes.close(a))
        assertTrue(routes.isCurrent(b))
        assertTrue(routes.close(b))
        val c = requireNotNull(routes.openRemoved(routes.page.value as RemovedSettingsPage.Root) { true })
        assertTrue(routes.close(c))
        val d = requireNotNull(routes.openRemoved(routes.page.value as RemovedSettingsPage.Root) { true })
        assertNotSame(c, d)
        assertFalse(routes.isCurrent(c))
        assertFalse(routes.close(c))
        assertTrue(routes.isCurrent(d))
    }
}
