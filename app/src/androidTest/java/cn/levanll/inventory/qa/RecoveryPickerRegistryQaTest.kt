package cn.levanll.inventory.qa

import android.net.Uri
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.ui.RegistryRecoveryPicker
import cn.levanll.inventory.ui.RECOVERY_DOCUMENT_FILENAME
import org.junit.Test

/** Actual AndroidX registry + product adapter; fake onLaunch never opens a provider or picker. */
class RecoveryPickerRegistryQaTest {
    private class Owner : LifecycleOwner {
        private val state = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = state
        fun resume() { state.currentState = Lifecycle.State.RESUMED }
        fun destroy() { state.currentState = Lifecycle.State.DESTROYED }
    }

    private class Registry : ActivityResultRegistry() {
        val codes = mutableListOf<Int>()
        var synchronous: Uri? = null
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
            options: ActivityOptionsCompat?) {
            check(input == RECOVERY_DOCUMENT_FILENAME)
            codes.add(requestCode)
            synchronous?.let { value ->
                synchronous = null
                dispatchResult(requestCode, value)
            }
        }
    }

    @Test fun exactRegistryCallbackAndRetiredTombstoneCannotRebind() {
        val inst = InstrumentationRegistry.getInstrumentation()
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            exactQaDevice(inst.targetContext, "cn.levanll.inventory.next"))
        val synchronous = Uri.parse("content://synthetic.registry/first")
        val retired = Uri.parse("content://synthetic.registry/retired")
        val fresh = Uri.parse("content://synthetic.registry/fresh")
        val values = mutableListOf<Uri?>()
        inst.runOnMainSync {
            val owner = Owner()
            val registry = Registry()
            owner.resume()
            val picker = RegistryRecoveryPicker(registry, owner.lifecycle)
            val one = picker.register { values.add(it) }
            registry.synchronous = synchronous
            one.launch()
            check(values == listOf(synchronous))
            one.retire()
            val two = picker.register { error("qa_retired_callback") }
            two.launch()
            two.retire() // retain ownerless tombstone while result is in flight
            val three = picker.register { values.add(it) }
            three.launch()
            check(registry.codes.size == 3 && registry.codes.distinct().size == 3)
            check(registry.dispatchResult(registry.codes[1], retired))
            check(values == listOf(synchronous))
            check(registry.dispatchResult(registry.codes[2], fresh))
            check(values == listOf(synchronous, fresh))
            three.retire()
            owner.destroy()
        }
        inst.waitForIdleSync()
        check(values == listOf(synchronous, fresh))
        // No URI ever provided to a ContentResolver.
        inst.sendStatus(2, android.os.Bundle().apply { putString("qa_recovery_marker", "REGISTRY_TOMBSTONE") })
    }
}
