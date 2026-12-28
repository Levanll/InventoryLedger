package cn.levanll.inventory.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginalRestartReconciliationTest {
    private val target=OriginalInstallFence.Target("1.4.2",8,"1.4.4",10,3017184,"a".repeat(64))
    private val record=OriginalInstallFence.Record(target,OriginalInstallFence.Phase.COMMIT_RESERVED,
        OriginalInstallFence.Session(7,0))
    private val identity=OriginalInstallTrust.Identity(OriginalUpdateTrust.PACKAGE,"1.4.4",10,
        listOf(OriginalUpdateTrust.SIGNER),false)

    @Test fun onlyCompleteExactTargetAndOriginalTrustedNondebugIdentityMatches() {
        assertTrue(OriginalInstallFence.restartTargetMatches(record,identity))
        for(phase in OriginalInstallFence.Phase.entries.filter{it!=OriginalInstallFence.Phase.COMMIT_RESERVED}){
            val session=record.session.takeUnless{phase==OriginalInstallFence.Phase.CREATING}
            assertFalse(OriginalInstallFence.restartTargetMatches(record.copy(phase=phase,session=session),identity))
        }
        assertFalse(OriginalInstallFence.restartTargetMatches(record.copy(session=null),identity))
        assertFalse(OriginalInstallFence.restartTargetMatches(record.copy(target=target.copy(bytes=0)),identity))
        assertFalse(OriginalInstallFence.restartTargetMatches(record.copy(target=target.copy(sha256="A".repeat(64))),identity))
        assertFalse(OriginalInstallFence.restartTargetMatches(record,identity.copy(packageName=identity.packageName+".next")))
        assertFalse(OriginalInstallFence.restartTargetMatches(record,identity.copy(versionName="1.4.2")))
        assertFalse(OriginalInstallFence.restartTargetMatches(record,identity.copy(versionCode=8)))
        assertFalse(OriginalInstallFence.restartTargetMatches(record,identity.copy(versionName="1.4.5",versionCode=11)))
        assertFalse(OriginalInstallFence.restartTargetMatches(record,identity.copy(debuggable=true)))
        assertFalse(OriginalInstallFence.restartTargetMatches(record,identity.copy(signerSha256=emptyList())))
        assertFalse(OriginalInstallFence.restartTargetMatches(record,identity.copy(signerSha256=listOf("b".repeat(64)))))
        assertFalse(OriginalInstallFence.restartTargetMatches(record,identity.copy(signerSha256=listOf(OriginalUpdateTrust.SIGNER,"b".repeat(64)))))
    }
}
