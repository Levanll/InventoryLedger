package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.RestockLevel
import cn.levanll.inventory.domain.RestockNeed
import cn.levanll.inventory.domain.RestockObservation
import cn.levanll.inventory.i18n.Lang
import org.junit.Assert.*
import org.junit.Test

class RestockShareGateTest {
    private class Harness {
        val parent = Any()
        val foreground = Any()
        val gate = RestockShareGate()
        val terminal = RestockDialogState.Terminal(Any(), RestockObservation.Ready(listOf(
            RestockNeed(1,"Synthetic A","", "件",0,200,200,RestockLevel.DEPLETED),
            RestockNeed(2,"Synthetic B","", "瓶",100,200,100,RestockLevel.BELOW)
        )))
        var state: RestockDialogState = terminal
        var inventory = InventoryUiState(launchExpiryDecision = LaunchExpiryDecision.RESOLVED,
            expiredDialogShown = true)
        var showing = true
        var inbound = false
        var resumed = true
        var priority = InventoryModalPriority.NONE
        var pickerClosed = true
        var journalClosed = true
        var lang = Lang.EN
        var languageEpoch = Any()
        private var liveCallsUntilHook=0
        private var liveHook:(()->Unit)?=null
        fun onNthLive(n:Int, hook:()->Unit) { liveCallsUntilHook=n;liveHook=hook }
        fun live():RestockShareLive {
            val observed=RestockShareLive(state,inventory,showing,inbound,resumed,priority,
                pickerClosed,journalClosed,lang,languageEpoch)
            if(liveHook!=null&&--liveCallsUntilHook==0){
                val hook=liveHook
                liveHook=null
                hook?.invoke()
            }
            // Deliberately return the pre-callback observation to model reentrancy.
            return observed
        }
        val route = RestockShareDialogRoute(parent,terminal,::live)
        init { gate.attachParent(parent);gate.resume(foreground);gate.attachRoute(route) }
        fun preview():RestockSharePane.Preview {
            gate.prepare(route,foreground,route.selectionTicket())
            return route.visiblePane() as RestockSharePane.Preview
        }
        fun reserve(p:RestockSharePane.Preview) = gate.reserve(route,p,foreground)
    }

    @Test fun oneExplicitPreviewAndOneReserveConsume() {
        val h=Harness()
        assertNull(h.reserve(RestockSharePane.Preview(
            (prepareRestockSharePreview(h.terminal,RestockFilter.ALL,Lang.EN,Any()) as RestockShareResult.Ready).preview,
            h.foreground,h.inventory,h.languageEpoch)))
        val p=h.preview()
        assertTrue(p.model.text.contains("Synthetic A"))
        val attempt=h.reserve(p)!!
        assertSame(RestockSharePane.ListView,h.route.visiblePane())
        assertNull(h.reserve(p))
        assertTrue(h.gate.consume(h.route,attempt,h.foreground))
        assertFalse(h.gate.consume(h.route,attempt,h.foreground))
        assertEquals(p.model.text,attempt.text)
        h.gate.finish(h.route,attempt,h.foreground,false)
        assertSame(RestockSharePane.ListView,h.route.visiblePane())
    }

    @Test fun staleListTicketCancelFilterAndLanguageAba() {
        val h=Harness()
        val old=h.route.selectionTicket()
        h.route.select(h.terminal,old,RestockFilter.BELOW)
        h.gate.prepare(h.route,h.foreground,old)
        assertSame(RestockSharePane.ListView,h.route.visiblePane())
        val p=h.preview()
        assertFalse(p.model.text.contains("Synthetic A"))
        h.route.cancelPreview(p)
        val q=h.preview()
        h.route.cancelPreview(p)
        assertSame(q,h.route.visiblePane())
        h.route.cancelPreview(q)
        val r=h.preview()
        h.lang=Lang.ZH;h.languageEpoch=Any()
        h.lang=Lang.EN;h.languageEpoch=Any()
        assertNull(h.reserve(r))
        assertSame(RestockSharePane.ListView,h.route.visiblePane())
        h.route.preemptIfIneligible()
        val fresh=h.preview()
        assertNotSame(r,fresh)
    }

    @Test fun actualLiveModalAndInventoryReadReplacementReject() {
        val toggles=listOf<(Harness)->Unit>(
            { it.showing=false }, { it.inbound=true }, { it.resumed=false },
            { it.priority=InventoryModalPriority.COUNT }, { it.priority=InventoryModalPriority.ZERO_DELETE },
            { it.priority=InventoryModalPriority.USED_DELETE }, { it.priority=InventoryModalPriority.EXPIRED },
            { it.pickerClosed=false }, { it.journalClosed=false },
            { it.inventory=it.inventory.copy(expiredDialogShown=false) },
            { it.inventory=it.inventory.copy() },
            { it.state=RestockDialogState.Loading(it.terminal.owner) },
            { it.state=RestockDialogState.Terminal(it.terminal.owner,it.terminal.result) }
        )
        for(change in toggles) {
            val h=Harness();val p=h.preview();change(h)
            assertNull(h.reserve(p))
            assertSame(RestockSharePane.ListView,h.route.visiblePane())
        }
    }

    @Test fun parentAndForegroundAbaRetireExistingPreview() {
        val h=Harness();val p=h.preview()
        val other=Any()
        h.gate.replaceParent(h.parent,other)
        h.gate.replaceParent(other,h.parent)
        h.gate.attachRoute(h.route)
        assertNull(h.reserve(p))
        h.gate.prepare(h.route,h.foreground,h.route.selectionTicket())
        assertSame(RestockSharePane.ListView,h.route.visiblePane())
        val next=RestockShareDialogRoute(h.parent,h.terminal,h::live)
        h.gate.attachRoute(next)
        h.gate.prepare(next,h.foreground,next.selectionTicket())
        val q=next.visiblePane() as RestockSharePane.Preview
        h.gate.pause();h.gate.resume(h.foreground)
        assertNull(h.gate.reserve(next,q,h.foreground))
        h.gate.prepare(next,h.foreground,next.selectionTicket())
        val fresh=next.visiblePane() as RestockSharePane.Preview
        assertNotSame(q,fresh)
        assertNull(h.gate.reserve(next,fresh,Any()))
    }

    @Test fun staleDetachedRouteCannotReplaceNewRoute() {
        val h=Harness();val p=h.preview()
        h.gate.detachRoute(h.route)
        val next=RestockShareDialogRoute(h.parent,h.terminal,h::live)
        h.gate.attachRoute(next)
        h.gate.attachRoute(h.route)
        h.gate.detachRoute(h.route)
        h.gate.prepare(next,h.foreground,next.selectionTicket())
        val fresh=next.visiblePane() as RestockSharePane.Preview
        assertNull(h.reserve(p))
        val a=h.gate.reserve(next,fresh,h.foreground)!!
        assertTrue(h.gate.consume(next,a,h.foreground))
        h.gate.finish(next,a,h.foreground,false)
    }

    @Test fun reservationRevocationAndLauncherFailureNoRetry() {
        val h=Harness();val first=h.preview();val a=h.reserve(first)!!
        h.gate.pause();h.gate.resume(h.foreground)
        assertFalse(h.gate.consume(h.route,a,h.foreground))
        val second=h.preview();val b=h.reserve(second)!!
        assertTrue(h.gate.consume(h.route,b,h.foreground))
        h.gate.finish(h.route,b,h.foreground,true)
        assertSame(RestockSharePane.LaunchFailed,h.route.visiblePane())
        assertNull(h.reserve(second))
        assertFalse(h.gate.consume(h.route,b,h.foreground))
        val third=h.preview()
        h.gate.finish(h.route,b,h.foreground,true)
        assertSame(third,h.route.visiblePane())
    }
    @Test fun consumeReentrantForegroundChangeCannotRemintReservation() {
        val h=Harness();val p=h.preview();val a=h.reserve(p)!!
        val newForeground=Any()
        h.onNthLive(2) { h.gate.pause();h.gate.resume(newForeground) }
        assertFalse(h.gate.consume(h.route,a,h.foreground))
        assertFalse(h.gate.confirmsConsumed(h.route,a,h.foreground))
        assertFalse(h.gate.confirmsConsumed(h.route,a,newForeground))
        h.gate.finish(h.route,a,h.foreground,true)
        assertSame(RestockSharePane.ListView,h.route.visiblePane())
        h.gate.prepare(h.route,newForeground,h.route.selectionTicket())
        val fresh=h.route.visiblePane() as RestockSharePane.Preview
        assertNotSame(p,fresh)
    }

    @Test fun consumeReentrantParentReplacementCannotLaunchOrClearNewRoute() {
        val h=Harness();val p=h.preview();val a=h.reserve(p)!!
        val parent=Any()
        val next=RestockShareDialogRoute(parent,h.terminal,h::live)
        lateinit var fresh:RestockSharePane.Preview
        h.onNthLive(2) {
            h.gate.replaceParent(h.parent,parent)
            h.gate.attachRoute(next)
            h.gate.prepare(next,h.foreground,next.selectionTicket())
            fresh=next.visiblePane() as RestockSharePane.Preview
        }
        assertFalse(h.gate.consume(h.route,a,h.foreground))
        assertFalse(h.gate.confirmsConsumed(h.route,a,h.foreground))
        h.gate.finish(h.route,a,h.foreground,true)
        assertSame(fresh,next.visiblePane())
    }

    @Test fun consumeReentrantRouteRetirementPreservesNewPreview() {
        val h=Harness();val p=h.preview();val a=h.reserve(p)!!
        lateinit var fresh:RestockSharePane.Preview
        h.onNthLive(2) { h.route.retire();fresh=h.preview() }
        assertFalse(h.gate.consume(h.route,a,h.foreground))
        assertFalse(h.gate.confirmsConsumed(h.route,a,h.foreground))
        h.gate.finish(h.route,a,h.foreground,true)
        assertSame(fresh,h.route.visiblePane())
    }

    @Test fun reserveAndFailureReentrancyDoNotReplaceNewPreview() {
        val h=Harness();val p=h.preview()
        lateinit var fresh:RestockSharePane.Preview
        h.onNthLive(2) { h.route.retire();fresh=h.preview() }
        assertNull(h.reserve(p))
        assertSame(fresh,h.route.visiblePane())
        val a=h.reserve(fresh)!!
        assertTrue(h.gate.consume(h.route,a,h.foreground))
        assertTrue(h.gate.confirmsConsumed(h.route,a,h.foreground))
        lateinit var newer:RestockSharePane.Preview
        h.onNthLive(2) { h.route.retire();newer=h.preview() }
        h.gate.finish(h.route,a,h.foreground,true)
        assertSame(newer,h.route.visiblePane())
        assertFalse(h.gate.confirmsConsumed(h.route,a,h.foreground))
    }

}
