package cn.levanll.inventory.domain

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AndroidOriginalUpdatePreferenceStoreTest {
    private fun fixtureContext(): Context {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext
        assertEquals("cn.levanll.inventory", app.packageName)
        assertEquals("cn.levanll.inventory.test", instrumentation.context.packageName)
        assertEquals(Process.myUid(), app.applicationInfo.uid)
        assertTrue(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        assertEquals(24, app.applicationInfo.minSdkVersion)
        assertEquals(34, app.applicationInfo.targetSdkVersion)
        assertEquals(34, Build.VERSION.SDK_INT)
        assertEquals("ranchu", Build.HARDWARE)
        assertEquals("sdk_gphone64_x86_64", Build.MODEL)
        assertEquals("google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys",
            Build.FINGERPRINT)
        assertEquals("synthetic-original-update-pref", InstrumentationRegistry.getArguments().getString("qaFixture"))
        assertTrue(app.databaseList().isEmpty())
        return app
    }
    private fun marker(value: String) {
        val bundle=Bundle()
        bundle.putString("original_native_prefs",value)
        InstrumentationRegistry.getInstrumentation().sendStatus(2,bundle)
    }
    @Test fun actualPrivateLegacyTypesCommitAndSingleProcessOwner() = runBlocking {
        val app=fixtureContext()
        marker("PREFS_PREFLIGHT")
        val prefs = app.getSharedPreferences(OriginalUpdateCheckPolicy.PREF, Context.MODE_PRIVATE)
        assertTrue(prefs.all.isEmpty())
        val sentinel = "qa_unrelated"
        val sentinelValue = "synthetic-preserve"
        assertTrue(prefs.edit().putString(sentinel,sentinelValue).commit())
        fun expected(vararg fields: Pair<String,Any?>) = mapOf<String,Any?>(sentinel to sentinelValue,*fields)
        // Separate synthetic malformed preferences; no repair or normalization.
        val synthetic = app.getSharedPreferences("qa_original_update_pref_types", Context.MODE_PRIVATE)
        assertTrue(synthetic.all.isEmpty())
        assertTrue(synthetic.edit().putString("enabled", "true").putInt("last_check_at", 4)
            .putString("unrelated", "fixture").commit())
        val invalid = AndroidOriginalUpdateRuntime.LegacyStore(synthetic)
        val observedInvalid = OriginalUpdateCheckPolicy.observe(invalid.snapshot())
        assertEquals(OriginalUpdateCheckPolicy.Consent.INVALID, observedInvalid.consent)
        assertFalse(observedInvalid.validLast)
        val beforeInvalid = synthetic.all.toMap()
        assertEquals(OriginalUpdateOwner.Commit.CONFLICT, invalid.compareAndCommit(
            observedInvalid, OriginalUpdateOwner.Mutation.SetConsent(false)))
        assertEquals(beforeInvalid, synthetic.all)
        marker("MALFORMED_UNCHANGED")

        val count = AtomicInteger()
        val closed = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val wire = OriginalBoundedTransport.Wire {
            val ordinal = count.incrementAndGet()
            if (ordinal == 3) {
                entered.countDown()
                check(release.await(30, TimeUnit.SECONDS))
            }
            object : OriginalBoundedTransport.Response {
                override val status = 404
                override val headers = emptyList<OriginalBoundedTransport.Header>()
                override val body = ByteArrayInputStream(byteArrayOf())
                override fun close() { body.close(); closed.incrementAndGet() }
            }
        }
        val bound = AndroidOriginalUpdateRuntime.bind(app, wire)
        assertSame(bound, AndroidOriginalUpdateRuntime.bind(app, wire))
        try {
            AndroidOriginalUpdateRuntime.bind(app, OriginalBoundedTransport.Wire { error("must not open") })
            fail("a second wire must not replace the process owner")
        } catch (_: IllegalStateException) { }
        val owner = bound.owner
        val installed = OriginalUpdateOwner.Installed("cn.levanll.inventory", "1.4.4", 10)
        assertEquals(OriginalUpdateCheckPolicy.Consent.MISSING, bound.observed().consent)
        assertFalse(owner.start(OriginalUpdateCheckPolicy.Trigger.AUTO, installed))
        assertFalse(owner.start(OriginalUpdateCheckPolicy.Trigger.MANUAL, installed))
        assertEquals(expected(), prefs.all)
        assertEquals(0, count.get())
        assertEquals(OriginalUpdateOwner.ConsentResult.SAVED, owner.changeConsent(false))
        assertEquals(expected("enabled" to false), prefs.all)
        assertFalse(owner.start(OriginalUpdateCheckPolicy.Trigger.MANUAL, installed))
        assertEquals(0, count.get())
        marker("MISSING_DENIED_NO_WORK")
        assertEquals(OriginalUpdateOwner.ConsentResult.SAVED, owner.changeConsent(true))
        assertEquals(expected("enabled" to true), prefs.all)
        assertTrue(owner.start(OriginalUpdateCheckPolicy.Trigger.AUTO, installed))
        withTimeout(5000) {
            while (owner.state() is OriginalUpdateOwner.State.Checking) delay(10)
        }
        assertEquals(OriginalUpdateOwner.State.NoVerifiedUpdate, owner.state())
        assertEquals(1, count.get())
        val timestamp = prefs.all["last_check_at"]
        assertTrue(timestamp is Long && timestamp > 0L)
        // Explicit same-value command drains any physical task and preserves timestamp.
        assertEquals(OriginalUpdateOwner.ConsentResult.SAVED, owner.changeConsent(true))
        assertEquals(expected("enabled" to true, "last_check_at" to timestamp), prefs.all)
        assertFalse(owner.start(OriginalUpdateCheckPolicy.Trigger.AUTO, installed))
        assertTrue(owner.start(OriginalUpdateCheckPolicy.Trigger.MANUAL, installed))
        withTimeout(5000) {
            while (owner.state() is OriginalUpdateOwner.State.Checking) delay(10)
        }
        assertEquals(2, count.get())
        assertEquals(OriginalUpdateOwner.ConsentResult.SAVED, owner.changeConsent(false))
        assertFalse(owner.start(OriginalUpdateCheckPolicy.Trigger.MANUAL, installed))
        assertEquals(2, count.get())
        assertEquals(false, prefs.all["enabled"])
        assertTrue(prefs.all["last_check_at"] is Long)
        assertEquals(2, closed.get())
        marker("TRUE_RESERVE_THROTTLE_MANUAL")

        // Real owner and Android prefs, synthetic blocking Wire only. A false
        // command persists before drain; a later true command cannot enable
        // while the old physical fake operation is still blocked.
        assertEquals(OriginalUpdateOwner.ConsentResult.SAVED, owner.changeConsent(true))
        assertTrue(owner.start(OriginalUpdateCheckPolicy.Trigger.MANUAL, installed))
        assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
        try {
            val revoke = async(start = CoroutineStart.UNDISPATCHED) { owner.changeConsent(false) }
            withTimeout(5000) { while (prefs.all["enabled"] != false) delay(10) }
            assertFalse(revoke.isCompleted)
            assertEquals(3, count.get())
            assertEquals(2, closed.get())
            assertFalse(owner.start(OriginalUpdateCheckPolicy.Trigger.MANUAL, installed))
            val allow = async(start = CoroutineStart.UNDISPATCHED) { owner.changeConsent(true) }
            // UNDISPATCHED enters the exact newer transition and suspends on old.join().
            assertFalse(allow.isCompleted)
            assertEquals(false, prefs.all["enabled"])
            assertFalse(owner.start(OriginalUpdateCheckPolicy.Trigger.MANUAL, installed))
            assertEquals(3, count.get())
            release.countDown()
            assertEquals(OriginalUpdateOwner.ConsentResult.DETACHED, withTimeout(5000) { revoke.await() })
            assertEquals(OriginalUpdateOwner.ConsentResult.SAVED, withTimeout(5000) { allow.await() })
            assertEquals(3, closed.get())
            assertEquals(3, count.get())
            assertEquals(OriginalUpdateOwner.State.Idle, owner.state())
            assertEquals(true, prefs.all["enabled"])
        } finally { release.countDown() }
        marker("REVOKE_DRAIN_EXACT")
        assertEquals(OriginalUpdateOwner.ConsentResult.SAVED, owner.changeConsent(false))
        assertEquals(false, prefs.all["enabled"])
        assertFalse(owner.start(OriginalUpdateCheckPolicy.Trigger.MANUAL, installed))
        assertEquals(3, count.get())
        assertEquals(sentinelValue,prefs.all[sentinel])
        assertEquals(setOf(sentinel,"enabled","last_check_at"),prefs.all.keys)
        assertTrue(app.databaseList().isEmpty())
        marker("TERMINAL_SENTINEL_NO_DB")
        // No deletion/reset of the real legacy file; disposable runner owns it.
    }

    @Test fun failedNativeAdapterCommitMayChangeRawButNeverAuthorizes() = runBlocking {
        val app=fixtureContext()
        marker("FAKE_PREFLIGHT")
        val backing = linkedMapOf<String, Any>()
        val editor = java.lang.reflect.Proxy.newProxyInstance(
            android.content.SharedPreferences.Editor::class.java.classLoader,
            arrayOf(android.content.SharedPreferences.Editor::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "putBoolean", "putLong" -> {
                    // Fake editor may expose a memory value before reporting a failed commit.
                    backing[args!![0] as String] = args[1]!!
                    proxy
                }
                "commit" -> false
                else -> error("unexpected synthetic editor method")
            }
        } as android.content.SharedPreferences.Editor
        val prefs = java.lang.reflect.Proxy.newProxyInstance(
            android.content.SharedPreferences::class.java.classLoader,
            arrayOf(android.content.SharedPreferences::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getAll" -> backing.toMap()
                "edit" -> editor
                else -> error("unexpected synthetic preferences method")
            }
        } as android.content.SharedPreferences
        val store = AndroidOriginalUpdateRuntime.LegacyStore(prefs)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        val opens = AtomicInteger()
        val owner = OriginalUpdateOwner(scope, Dispatchers.IO, store, { 100L }) { _, _, _ ->
            opens.incrementAndGet()
            null
        }
        try {
            assertEquals(OriginalUpdateOwner.ConsentResult.UNVERIFIED, owner.changeConsent(true))
            assertEquals(OriginalUpdateCheckPolicy.Consent.ALLOWED,
                OriginalUpdateCheckPolicy.observe(store.snapshot()).consent)
            assertFalse(owner.start(OriginalUpdateCheckPolicy.Trigger.MANUAL,
                OriginalUpdateOwner.Installed("cn.levanll.inventory", "1.4.4", 10)))
            assertEquals(0, opens.get())
            assertEquals(OriginalUpdateOwner.State.Unavailable, owner.state())
            marker("FAILED_COMMIT_RAW_TRUE_BLOCKED")
        } finally { owner.dispose(); scope.cancel() }
        assertTrue(app.databaseList().isEmpty())
        marker("FAKE_NO_DB")
    }
}
