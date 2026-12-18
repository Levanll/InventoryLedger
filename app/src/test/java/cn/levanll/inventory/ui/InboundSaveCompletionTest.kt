package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.AppException
import cn.levanll.inventory.domain.ErrCode
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Test

class InboundSaveCompletionTest {
    private class DeferredSave {
        var generation = 1
        var form = "A"
        val events = mutableListOf<String>()
        lateinit var completion: Continuation<String>

        fun start() {
            val captured = generation
            val work: suspend () -> Unit = {
                finishInboundSave(
                    saveMutex = Mutex(),
                    isCurrentForm = { generation == captured },
                    save = { suspendCoroutine<String> { completion = it } },
                    onCommitted = { events += "inventory refresh" },
                    onCurrentSuccess = { form = "closed"; events += "success:$it" },
                    onCurrentFailure = { form = "conflicted"; events += "failure:${it.code}" }
                )
            }
            work.startCoroutine(object : Continuation<Unit> {
                override val context = EmptyCoroutineContext
                override fun resumeWith(result: Result<Unit>) { result.getOrThrow() }
            })
        }

        fun openReplacement() {
            generation++ // Close.
            form = "closed"
            generation++ // Open B.
            form = "B"
        }
    }

    @Test
    fun staleSuccessfulSaveRefreshesInventoryWithoutClosingReplacementForm() {
        val fake = DeferredSave().apply { start(); openReplacement() }
        fake.completion.resumeWith(Result.success("A"))
        assertEquals(listOf("inventory refresh"), fake.events)
        assertEquals("B", fake.form)
    }

    @Test
    fun staleExpiryConflictDoesNotOpenConflictOnReplacementForm() {
        val fake = DeferredSave().apply { start(); openReplacement() }
        fake.completion.resumeWith(Result.failure(
            AppException(ErrCode.EXPIRY_BATCH_CONFLICT, "Different expiry")
        ))
        assertEquals(emptyList<String>(), fake.events)
        assertEquals("B", fake.form)
    }

    @Test
    fun currentSuccessfulSaveStillClosesItsOwnForm() {
        val fake = DeferredSave().apply { start() }
        fake.completion.resumeWith(Result.success("A"))
        assertEquals(listOf("inventory refresh", "success:A"), fake.events)
        assertEquals("closed", fake.form)
    }

    @Test
    fun currentConflictGoesToItsOwnFormWithoutInventoryRefresh() {
        val fake = DeferredSave().apply { start() }
        fake.completion.resumeWith(Result.failure(
            AppException(ErrCode.EXPIRY_BATCH_CONFLICT, "Different expiry")
        ))
        assertEquals(listOf("failure:EXPIRY_BATCH_CONFLICT"), fake.events)
        assertEquals("conflicted", fake.form)
    }
    @Test
    fun newerSameBarcodeSaveCannotFinishLearningBeforeOlderCommitLearning() {
        val mutex = Mutex()
        val events = mutableListOf<String>()
        var learnedBarcodeName: String? = null
        lateinit var resumeOlderLearning: Continuation<Unit>
        var generation = 1
        fun start(name: String) {
            val captured = generation
            val task: suspend () -> Unit = {
                finishInboundSave(
                    saveMutex = mutex,
                    isCurrentForm = { captured == generation },
                    save = { events += "commit:$name"; name },
                    onCommitted = {
                        if (name == "A") suspendCoroutine<Unit> { resumeOlderLearning = it }
                        learnedBarcodeName = name // Both saves target the same barcode.
                        events += "learn:$name"
                    },
                    onCurrentSuccess = { events += "success:$it" },
                    onCurrentFailure = { throw it }
                )
            }
            task.startCoroutine(object : Continuation<Unit> {
                override val context = EmptyCoroutineContext
                override fun resumeWith(result: Result<Unit>) { result.getOrThrow() }
            })
        }
        start("A")
        generation++
        start("B")
        assertEquals(listOf("commit:A"), events)
        resumeOlderLearning.resumeWith(Result.success(Unit))
        assertEquals(listOf("commit:A", "learn:A", "commit:B", "learn:B", "success:B"), events)
        assertEquals("B", learnedBarcodeName)
    }
}
