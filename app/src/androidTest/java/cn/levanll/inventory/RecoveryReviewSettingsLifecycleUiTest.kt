package cn.levanll.inventory

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/** Actual held transaction → Loading → user close/back/tab/lifecycle preemption. */
@OptIn(ExperimentalTestApi::class)
class RecoveryReviewSettingsLifecycleUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private enum class Gate { NEW, HELD, RELEASED, TIMEOUT, ERROR }

    @Test fun actualQueuedLoadingCloseBackTabAndLifecycleNeverPublishStaleCounts() {
        val qa = RecoveryReviewUiQa(compose)
        qa.checkEnvironment(setOf("normal"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            lateinit var activity: MainActivity
            scenario.onActivity {
                activity = it
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            qa.awaitReady(vm)
            val db = AppDatabase.get(qa.context)
            val before = qa.snapshot(db)
            qa.openSettings(true)
            qa.openReview(true)
            qa.idle(true)

            // One fresh bounded, actually held writer lane for each user path.
            // No data writes by the gate and no snapshot during the held lane.
            fun loadingThen(action: () -> Unit, afterRelease: () -> Unit) {
                qa.idle(true)
                val entered = CompletableDeferred<Long>()
                val release = CompletableDeferred<Unit>()
                val state = AtomicReference(Gate.NEW)
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val job = scope.launch {
                    try {
                        db.withTransaction {
                            check(state.compareAndSet(Gate.NEW, Gate.HELD))
                            entered.complete(SystemClock.elapsedRealtime())
                            withTimeout(45_000) { release.await() }
                        }
                        check(state.compareAndSet(Gate.HELD, Gate.RELEASED))
                    } catch (_: TimeoutCancellationException) {
                        state.set(Gate.TIMEOUT)
                    } catch (_: Exception) {
                        state.set(Gate.ERROR)
                    }
                }
                try {
                    val enteredAt = runBlocking { withTimeout(10_000) { entered.await() } }
                    fun held() {
                        assertEquals(Gate.HELD, state.get())
                        assertTrue(job.isActive && !release.isCompleted &&
                            SystemClock.elapsedRealtime() - enteredAt < 45_000)
                    }
                    held()
                    qa.check()
                    compose.onNodeWithTag("recovery.review.list").performScrollToNode(hasTestTag("recovery.review.loading"))
                    compose.onNodeWithTag("recovery.review.loading").assertIsDisplayed()
                    compose.onNodeWithTag("recovery.review.check").assertIsNotEnabled()
                    compose.onAllNodesWithTag("recovery.review.ready").assertCountEquals(0)
                    compose.onAllNodesWithTag("recovery.review.unavailable").assertCountEquals(0)
                    held()
                    action()
                    held() // no fallback if gate expired or release happened prematurely
                    assertTrue("actual transaction released once", release.complete(Unit))
                    runBlocking { withTimeout(10_000) { job.join() } }
                    assertEquals(Gate.RELEASED, state.get())
                    afterRelease()
                    qa.idle(true)
                    qa.entireReview(qa.scopeText(true) + mapOf("idle" to "尚未检查。点击下方按钮开始。"))
                    assertArrayEquals("preempted read must leave all six tables and sequences unchanged",
                        before, qa.snapshot(db))
                } finally {
                    release.complete(Unit)
                    scope.cancel()
                    runBlocking { withTimeout(10_000) { job.join() } }
                }
            }
            loadingThen(
                action = { qa.closeReview() },
                afterRelease = { qa.openReview(true) }
            )
            loadingThen(
                action = {
                    qa.inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("recovery.review.screen").fetchSemanticsNodes().isEmpty()
                    }
                    qa.waitTag("settings.version")
                },
                afterRelease = { qa.openReview(true) }
            )
            loadingThen(
                action = {
                    val stockTab = hasText("库存") and qa.role(Role.Tab)
                    qa.touch(compose.onNode(stockTab), "Inventory tab")
                    compose.onNode(stockTab).assertIsSelected()
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("recovery.review.screen").fetchSemanticsNodes().isEmpty()
                    }
                },
                afterRelease = { qa.openSettings(true); qa.openReview(true) }
            )
            loadingThen(
                action = {
                    scenario.moveToState(Lifecycle.State.STARTED)
                    assertEquals(Lifecycle.State.STARTED, scenario.state)
                },
                afterRelease = {
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    scenario.onActivity {
                        assertSame("same Activity, not recreation", activity, it)
                        assertSame(vm, ViewModelProvider(it)[MainViewModel::class.java])
                    }
                    qa.waitTag("recovery.review.screen")
                }
            )
            // After all preemptions, only a new explicit action can get a report.
            qa.check()
            qa.awaitTerminal()
            qa.reviewText("empty", "本次检查未发现合约异常；不代表可以安全恢复。")
            qa.closeReview()
            assertArrayEquals(before, qa.snapshot(db))
        }
    }
}
