package cn.levanll.inventory.ui

import java.util.ArrayDeque
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanSessionTest {
    private class UiQueue : Executor {
        private val tasks = ArrayDeque<Runnable>()
        val pending: Int get() = tasks.size

        override fun execute(command: Runnable) {
            tasks.add(command)
        }

        fun drain() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    @Test
    fun onlyFirstFrameCanReachOpenSession() {
        val ui = UiQueue()
        val seen = mutableListOf<String>()
        val session = ScanSession(ui)
        assertTrue(session.acceptsFrames)
        session.offer("synthetic-first") { seen.add(it) }
        session.offer("synthetic-duplicate") { seen.add(it) }
        assertFalse(session.acceptsFrames)
        assertEquals(1, ui.pending)
        ui.drain()
        assertEquals(listOf("synthetic-first"), seen)
    }

    @Test
    fun queuedOldResultDoesNotReachReopenedSession() {
        val ui = UiQueue()
        val seen = mutableListOf<String>()
        val old = ScanSession(ui)
        old.offer("synthetic-old") { seen.add(it) }
        old.close()
        val current = ScanSession(ui)
        current.offer("synthetic-current") { seen.add(it) }
        assertEquals(2, ui.pending)
        ui.drain()
        assertEquals(listOf("synthetic-current"), seen)
    }

    @Test
    fun resultDecodedAfterCloseNeverQueuesDelivery() {
        val ui = UiQueue()
        val seen = mutableListOf<String>()
        val session = ScanSession(ui)
        session.close()
        session.close()
        session.offer("synthetic-late") { seen.add(it) }
        assertFalse(session.isOpen)
        assertFalse(session.acceptsFrames)
        assertEquals(0, ui.pending)
        ui.drain()
        assertTrue(seen.isEmpty())
    }
}
