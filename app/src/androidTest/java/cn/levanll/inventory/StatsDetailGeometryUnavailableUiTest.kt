package cn.levanll.inventory

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.StatsDetailPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual geometry and actual synthetic CursorWindow failure, no production failure hook. */
class StatsDetailGeometryUnavailableUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualHistoryFixedTextGeometryAndFailedSameScopeManualRetryBothLanguages() {
        val qa = StatsDetailUiQa(compose)
        qa.checkEnvironment(setOf("normal", "compact", "stacked"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity {
                check(qa.exactConfiguration(it.resources.configuration))
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            qa.awaitInventory(vm)
            qa.openStats(vm, true, emptySet())
            val virgin = qa.snapshot()
            for (zh in listOf(true, false)) {
                if (!zh) qa.changeLanguage(false)
                scenario.onActivity { check(qa.exactConfiguration(it.resources.configuration)) }
                qa.openAll(zh)
                qa.ready(vm, null, emptyList())
                qa.detailText("title", if (zh) "${qa.monthLabel(true)}全部流水" else "All records in ${qa.monthLabel(false)}")
                qa.detailText("month", qa.monthLabel(zh))
                qa.detailText("empty", if (zh) "该月没有记录" else "No records for this month")
                qa.fullButton("back", if (zh) "返回" else "Back")
                qa.close(vm)
                assertArrayEquals(virgin, qa.snapshot())
            }
            qa.changeLanguage(true)
            val good = qa.seed("Good")
            val bad = qa.seed("Bad")
            qa.seedBlobNote(bad)
            qa.proveBlobReadFailure(bad)
            println("STATS_DETAIL_ACTUAL_BLOB_READ_FAILURE_CONFIRMED")
            val before = runBlocking(Dispatchers.IO) { qa.rawDigest(qa.db) }
            qa.touch(compose.onNode(qa.tab(true, false)), "Inventory tab")
            qa.openStats(vm, true, setOf(good.item, bad.item))
            for (zh in listOf(true, false)) {
                if (!zh) qa.changeLanguage(false)
                scenario.onActivity { check(qa.exactConfiguration(it.resources.configuration)) }
                val back = if (zh) "返回" else "Back"
                val retry = if (zh) "重试" else "Retry"
                val message = if (zh) "无法读取所选流水。可手动重试。" else "Could not read the selected records. You can retry manually."
                qa.openItem(good, zh)
                qa.ready(vm, good.item, listOf(good.record))
                qa.detailText("title", if (zh) "QA Same（Good）" else "QA Same (Good)")
                qa.detailText("month", qa.monthLabel(zh))
                qa.fullButton("back", back)
                qa.close(vm)
                qa.openItem(bad, zh)
                val failed = qa.unavailable(vm, bad.item)
                qa.detailText("title", if (zh) "QA Same（Bad）" else "QA Same (Bad)")
                qa.detailText("month", qa.monthLabel(zh))
                qa.detailText("unavailable", message)
                qa.fullButton("retry", retry)
                qa.fullButton("back", back)
                compose.onAllNodesWithText("Unable to convert", substring = true).assertCountEquals(0)
                compose.onAllNodesWithText("4142", substring = true).assertCountEquals(0)
                compose.onAllNodesWithText("QA initial", substring = true).assertCountEquals(0)
                val gate = StatsDetailUiQa.QueryGate(qa.db)
                try {
                    gate.enter()
                    qa.touch(compose.onNodeWithTag("stats.detail.retry"), "Retry", 48f)
                    val loading = vm.statsState.value.detail as StatsDetailPhase.Loading
                    assertNotSame(failed.request, loading.request)
                    assertEquals(failed.request.target, loading.request.target)
                    assertEquals(failed.request.month, loading.request.month)
                    assertEquals(failed.request.tab, loading.request.tab)
                    qa.detailText("loading", if (zh) "正在读取所选流水…" else "Reading selected records…")
                    qa.fullButton("back", back)
                    compose.onAllNodesWithTag("stats.detail.retry").assertCountEquals(0)
                    compose.onAllNodesWithTag("stats.detail.unavailable").assertCountEquals(0)
                    assertTrue(vm.statsState.value.detailRows.isEmpty())
                    gate.held()
                    gate.releaseOnce()
                    val retried = qa.unavailable(vm, bad.item)
                    assertSame(loading.request, retried.request)
                    qa.detailText("unavailable", message)
                    qa.fullButton("retry", retry)
                    qa.fullButton("back", back)
                    assertSame(retried, vm.statsState.value.detail)
                } finally { gate.cleanup() }
                qa.close(vm)
                assertArrayEquals(before, runBlocking(Dispatchers.IO) { qa.rawDigest(qa.db) })
            }
        }
    }
}
