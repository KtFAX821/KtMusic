package com.neomusic.qq

import com.neomusic.qq.ui.PlaybackRecoveryController
import com.neomusic.qq.ui.RetryScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRecoveryTest {

    private class FakeScheduler : RetryScheduler {
        val postedDelays = mutableListOf<Long>()
        val pending = mutableListOf<Runnable>()
        override fun post(action: Runnable) {
            postedDelays.add(0L)
            pending.add(action)
        }
        override fun postDelayed(delayMs: Long, action: Runnable) {
            postedDelays.add(delayMs)
            pending.add(action)
        }
        override fun remove(action: Runnable) {
            pending.remove(action)
        }
        fun runAll() {
            val copy = pending.toList()
            pending.clear()
            copy.forEach { it.run() }
        }
    }

    @Test
    fun `online errors back off at 1s 3s 6s and exhaust on 4th attempt`() {
        val scheduler = FakeScheduler()
        val failedHosts = mutableListOf<String>()
        val controller = PlaybackRecoveryController(
            scheduler = scheduler,
            onMarkHostFailed = { failedHosts.add(it) },
            onRecordError = {},
        )
        val retries = mutableListOf<Pair<Long, Boolean>>()
        val cb: (Long, Boolean) -> Unit = { pos, sw -> retries.add(pos to sw) }

        assertTrue(controller.handleError(2001, 42_000L, "cdn-a.test", cb))
        assertTrue(controller.handleError(2001, 42_000L, "cdn-b.test", cb))
        assertTrue(controller.handleError(2001, 42_000L, "cdn-c.test", cb))
        assertFalse(controller.handleError(2001, 42_000L, "cdn-d.test", cb))

        assertEquals(listOf(1000L, 3000L, 6000L), scheduler.postedDelays)
        assertEquals(listOf("cdn-a.test", "cdn-b.test", "cdn-c.test", "cdn-d.test"), failedHosts)

        scheduler.runAll()
        assertEquals(1, retries.size) // previous pending tasks were cancelled on new retry
        assertEquals(42_000L to true, retries.single())
    }

    @Test
    fun `offline error suspends and auto-resumes when network returns then restores seek position`() {
        val scheduler = FakeScheduler()
        val controller = PlaybackRecoveryController(
            scheduler = scheduler,
            onMarkHostFailed = {},
            onRecordError = {},
        )
        val resumed = mutableListOf<Pair<Long, Boolean>>()

        controller.onNetworkLost(hasOtherActiveNetwork = false)
        assertFalse(controller.isOnline)

        assertTrue(controller.handleError(2001, 88_500L, "cdn-a.test") { pos, sw -> resumed.add(pos to sw) })
        assertTrue(controller.waitingForNetwork)
        assertTrue(scheduler.postedDelays.isEmpty())

        // Network returns -> triggers immediate resume
        controller.onNetworkAvailable()
        assertFalse(controller.waitingForNetwork)
        scheduler.runAll()
        assertEquals(listOf(88_500L to true), resumed)

        // Player reaches READY -> returns 88_500L to seek back and clears state
        assertEquals(88_500L, controller.onReadyState())
        assertEquals(-1L, controller.onReadyState())
        assertEquals(0, controller.retryCount)
    }

    @Test
    fun `2008 cache corruption triggers immediate recovery without consuming backoff`() {
        val scheduler = FakeScheduler()
        val controller = PlaybackRecoveryController(
            scheduler = scheduler,
            onMarkHostFailed = {},
            onRecordError = {},
        )
        assertTrue(controller.handleError(PlaybackRecoveryController.ERROR_CODE_CACHE_OUT_OF_RANGE, 15_000L, "cdn-a.test") { _, _ -> })
        assertEquals(listOf(0L), scheduler.postedDelays)
        assertEquals(0, controller.retryCount)
    }
}
