package cn.levanll.inventory

import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.StatsDetailPhase
import cn.levanll.inventory.ui.StatsDetailTarget
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual app query executor ownership, four real UI/lifecycle preemptions, no writes. */
class StatsDetailLifecycleUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualQueuedLoadingBackTabAndBackgroundNeverReopenStaleHistory() {
        val qa = StatsDetailUiQa(compose)
        qa.checkEnvironment(setOf("normal"))
        val item = qa.seed("Only")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            lateinit var activity: MainActivity
            scenario.onActivity {
                activity = it
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            qa.awaitInventory(vm, setOf(item.item))
            qa.openStats(vm, true, setOf(item.item))
            val before = qa.snapshot()
            fun heldThen(action: () -> Unit, after: () -> Unit) {
                qa.awaitOverview(vm, setOf(item.item))
                val gate = StatsDetailUiQa.QueryGate(qa.db)
                try {
                    gate.enter()
                    qa.openItem(item, true)
                    val loading = vm.statsState.value.detail as StatsDetailPhase.Loading
                    assertEquals(item.item, (loading.request.target as StatsDetailTarget.Item).id)
                    qa.detailText("loading", "正在读取所选流水…")
                    qa.fullButton("back", "返回")
                    compose.onAllNodesWithTag("stats.detail.retry").assertCountEquals(0)
                    assertTrue(vm.statsState.value.detailRows.isEmpty())
                    gate.held()
                    action()
                    assertTrue(vm.statsState.value.detail is StatsDetailPhase.Closed)
                    gate.held()
                    gate.releaseOnce()
                    after()
                    qa.awaitOverview(vm, setOf(item.item))
                    assertTrue(vm.statsState.value.detailRows.isEmpty())
                    assertArrayEquals(before, qa.snapshot())
                    // Explicit new request succeeds; detached old work cannot replace it.
                    qa.openItem(item, true)
                    val ready = qa.ready(vm, item.item, listOf(item.record))
                    assertNotSame(loading.request, ready.request)
                    qa.close(vm)
                    assertArrayEquals(before, qa.snapshot())
                } finally { gate.cleanup() }
            }
            heldThen(
                action = { qa.close(vm) },
                after = {}
            )
            heldThen(
                action = {
                    qa.inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    compose.waitUntil(10_000) { vm.statsState.value.detail is StatsDetailPhase.Closed &&
                        compose.onAllNodesWithTag("stats.detail.screen").fetchSemanticsNodes().isEmpty() }
                },
                after = {}
            )
            heldThen(
                action = {
                    qa.touch(compose.onNode(qa.tab(true, false)), "Inventory tab")
                    compose.onNode(qa.tab(true, false)).assertIsSelected()
                    compose.onAllNodesWithTag("stats.detail.screen").assertCountEquals(0)
                },
                after = { qa.openStats(vm, true, setOf(item.item)) }
            )
            heldThen(
                action = {
                    scenario.moveToState(Lifecycle.State.STARTED)
                    assertEquals(Lifecycle.State.STARTED, scenario.state)
                },
                after = {
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    scenario.onActivity {
                        assertSame(activity, it)
                        assertSame(vm, ViewModelProvider(it)[MainViewModel::class.java])
                    }
                }
            )
        }
    }
}
