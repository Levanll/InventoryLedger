package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.AndroidOriginalUpdateRuntime
import cn.levanll.inventory.domain.OriginalUpdateCheckPolicy
import cn.levanll.inventory.domain.OriginalUpdateOwner
import org.junit.Assert.*
import org.junit.Test

class OriginalUpdaterUiStateTest {
    private fun state(consent:OriginalUpdateCheckPolicy.Consent,valid:Boolean=true,ready:Boolean=true,
        trusted:Boolean=true,held:Boolean=false,start:Boolean=true,busy:Boolean=false)=OriginalUpdateUiState(
        loaded=true,channelReady=ready,
        observed=AndroidOriginalUpdateRuntime.Bound.UiObservation(OriginalUpdateOwner.State.Idle,
            OriginalUpdateOwner.UiAdmission(held,start,!held),
            OriginalUpdateCheckPolicy.Observed(consent,null,valid),trusted,false,null,null,true),
        busy=busy)
    @Test fun exactLegacyConsentAndHoldProjectionNeverInfersAllow(){
        val missing=state(OriginalUpdateCheckPolicy.Consent.MISSING)
        assertTrue(missing.canEnable);assertTrue(missing.canDisable);assertFalse(missing.canManual)
        val denied=state(OriginalUpdateCheckPolicy.Consent.DENIED)
        assertTrue(denied.canEnable);assertFalse(denied.canDisable);assertFalse(denied.canManual)
        val allowed=state(OriginalUpdateCheckPolicy.Consent.ALLOWED)
        assertTrue(allowed.canEnable);assertTrue(allowed.canDisable);assertTrue(allowed.canManual)
        val invalid=state(OriginalUpdateCheckPolicy.Consent.INVALID)
        assertFalse(invalid.canEnable);assertFalse(invalid.canDisable);assertFalse(invalid.canManual)
        val invalidTime=state(OriginalUpdateCheckPolicy.Consent.ALLOWED,valid=false)
        assertFalse(invalidTime.canEnable);assertFalse(invalidTime.canDisable);assertFalse(invalidTime.canManual)
        val held=state(OriginalUpdateCheckPolicy.Consent.ALLOWED,ready=false,held=true,start=false)
        assertFalse(held.canEnable);assertTrue(held.canDisable);assertFalse(held.canManual)
        val debug=state(OriginalUpdateCheckPolicy.Consent.ALLOWED,ready=false,trusted=false,start=false)
        assertFalse(debug.canEnable);assertFalse(debug.canDisable);assertFalse(debug.canManual)
        val busy=state(OriginalUpdateCheckPolicy.Consent.ALLOWED,busy=true)
        assertFalse(busy.canEnable);assertTrue(busy.canDisable);assertFalse(busy.canManual)
        val busyDenied=state(OriginalUpdateCheckPolicy.Consent.DENIED,busy=true)
        assertTrue(busyDenied.canDisable);assertFalse(busyDenied.canEnable)
        val proxy=allowed.copy(observed=allowed.observed!!.copy(proxyDirect=false))
        assertFalse(proxy.canManual);assertTrue(proxy.canDisable)
        assertFalse(OriginalUpdateUiState().canManual)
    }
}
