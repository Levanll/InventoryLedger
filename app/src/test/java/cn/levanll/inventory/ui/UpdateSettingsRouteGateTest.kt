package cn.levanll.inventory.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class UpdateSettingsRouteGateTest {
    @Test fun queuedActionAfterChildOrParentExitCannotLaunchUnderSameResumedForeground()=runBlocking {
        val gate=UpdateSettingsRouteGate()
        val foreground=Any()
        val parent=Any()
        val routes=RemovedSettingsRoutes()
        val root=routes.page.value as RemovedSettingsPage.Root
        gate.attachParent(parent)
        val lease=gate.attachRoot(parent,foreground,routes,root)!!
        assertTrue(gate.current(lease,foreground))
        var launches=0
        val release=CompletableDeferred<Unit>()
        val queued=launch(start=CoroutineStart.UNDISPATCHED){
            release.await()
            if(gate.current(lease,foreground))launches++
        }
        val child=routes.openRecovery(root){true}!!
        release.complete(Unit);queued.join()
        assertEquals(0,launches)
        assertFalse(gate.current(lease,foreground))
        assertTrue(routes.close(child))
        val second=gate.attachRoot(parent,foreground,routes,routes.page.value as RemovedSettingsPage.Root)!!
        assertNotSame(lease,second)
        assertFalse(gate.current(lease,foreground));assertTrue(gate.current(second,foreground))
        val later=CompletableDeferred<Unit>()
        val queuedSecond=launch(start=CoroutineStart.UNDISPATCHED){
            later.await()
            if(gate.current(second,foreground))launches++
        }
        gate.detachParent(parent)
        later.complete(Unit);queuedSecond.join()
        assertEquals(0,launches)
        assertFalse(gate.current(second,foreground))
        assertNull(gate.attachRoot(parent,foreground,routes,routes.page.value as RemovedSettingsPage.Root))
    }

    @Test fun disposedRootOrNewForegroundCannotReviveOldLease(){
        val gate=UpdateSettingsRouteGate();val parent=Any();val foreground=Any()
        val routes=RemovedSettingsRoutes();val root=routes.page.value as RemovedSettingsPage.Root
        gate.attachParent(parent)
        val first=gate.attachRoot(parent,foreground,routes,root)!!
        assertFalse(gate.current(first,Any()))
        routes.dispose()
        assertFalse(gate.current(first,foreground))
        gate.invalidateRoot()
        val next=RemovedSettingsRoutes()
        val second=gate.attachRoot(parent,foreground,next,next.page.value as RemovedSettingsPage.Root)!!
        gate.detachRoot(first)
        assertTrue(gate.current(second,foreground))
        gate.clearParent()
        assertFalse(gate.current(second,foreground))
    }
    @Test fun permissionAttemptCannotRepeatAcrossRootAbaWithinSameForeground(){
        val gate=UpdateSettingsRouteGate();val attempt=UpdateSettingsRouteGate.NavigationAttempt()
        val parent=Any();val foreground=Any();val selection=Any()
        val routes=RemovedSettingsRoutes();val root=routes.page.value as RemovedSettingsPage.Root
        gate.attachParent(parent)
        val initial=gate.attachRoot(parent,foreground,routes,root)!!
        assertTrue(attempt.reserve(initial,selection))
        val child=routes.openRecovery(root){true}!!
        assertTrue(routes.close(child))
        val sameForeground=gate.attachRoot(parent,foreground,routes,routes.page.value as RemovedSettingsPage.Root)!!
        assertNotSame(initial,sameForeground)
        assertTrue(gate.current(sameForeground,foreground))
        assertFalse(attempt.canAttempt(sameForeground,selection))
        assertFalse(attempt.reserve(sameForeground,selection))
        gate.invalidateRoot()
        val resumed=Any()
        val newForeground=gate.attachRoot(parent,resumed,routes,routes.page.value as RemovedSettingsPage.Root)!!
        assertTrue(gate.current(newForeground,resumed))
        assertTrue(attempt.reserve(newForeground,selection))
        assertFalse(attempt.reserve(newForeground,selection))
    }
}
