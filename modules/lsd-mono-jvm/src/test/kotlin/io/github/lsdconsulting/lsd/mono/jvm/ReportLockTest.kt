package io.github.lsdconsulting.lsd.mono.jvm

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** The report lock's waits (R3): what report writing and the app run's exit wait on. */
class ReportLockTest {
    private val lock = ReportLock()

    @Test
    fun `a signal wakes a waiter, which returns once its condition no longer holds`() {
        var busy = true
        val waiting = CountDownLatch(1)
        val done = AtomicBoolean()
        val waiter =
            thread {
                synchronized(lock) {
                    waiting.countDown()
                    lock.awaitWhile("the test") { busy }
                }
                done.set(true)
            }
        assertTrue(waiting.await(5, TimeUnit.SECONDS))
        // A signal while the condition still holds sends the waiter back to waiting.
        synchronized(lock) { lock.signal() }
        Thread.sleep(50)
        assertFalse(done.get(), "still waiting while the condition holds")
        synchronized(lock) {
            busy = false
            lock.signal()
        }
        waiter.join(5_000)
        assertTrue(done.get())
    }

    @Test
    fun `one signal wakes every waiter, so two waiters both return`() {
        var busy = true
        val done = listOf(AtomicBoolean(), AtomicBoolean())
        val waiters =
            done.map { flag ->
                thread {
                    synchronized(lock) { lock.awaitWhile("the test") { busy } }
                    flag.set(true)
                }
            }
        waiters.forEach { assertTrue(awaitState(it, Thread.State.WAITING), "both waiters wait") }
        synchronized(lock) {
            busy = false
            lock.signal()
        }
        waiters.forEach { it.join(5_000) }
        assertTrue(done.all { it.get() }, "one signal woke both waiters")
    }

    private fun awaitState(
        thread: Thread,
        state: Thread.State,
    ): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (thread.state != state) {
            if (System.nanoTime() > deadline) return false
            Thread.sleep(5)
        }
        return true
    }

    @Test
    fun `a timed wait gives up when its time runs out`() {
        val started = System.nanoTime()
        val met = synchronized(lock) { lock.awaitWhile(40, "the test") { true } }
        val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertFalse(met)
        assertTrue(waited >= 35, "waited $waited ms")
    }

    @Test
    fun `a timed wait returns at once when nothing is waited for, and when a signal ends it`() {
        assertTrue(synchronized(lock) { lock.awaitWhile(10_000, "the test") { false } })
        var busy = true
        val waiting = CountDownLatch(1)
        val met = AtomicBoolean()
        val waiter =
            thread {
                synchronized(lock) {
                    waiting.countDown()
                    met.set(lock.awaitWhile(10_000, "the test") { busy })
                }
            }
        assertTrue(waiting.await(5, TimeUnit.SECONDS))
        synchronized(lock) {
            busy = false
            lock.signal()
        }
        waiter.join(5_000)
        assertTrue(met.get())
    }

    @Test
    fun `an interrupted wait says what it waited for and keeps the interrupt`() {
        Thread.currentThread().interrupt()
        try {
            val failure = assertThrows<IllegalStateException> { synchronized(lock) { lock.awaitWhile("in-flight scenario completions") { true } } }
            assertEquals("Interrupted while waiting for in-flight scenario completions", failure.message)
            assertTrue(Thread.currentThread().isInterrupted, "the interrupt is kept")
        } finally {
            Thread.interrupted()
        }
        Thread.currentThread().interrupt()
        try {
            val failure = assertThrows<IllegalStateException> { synchronized(lock) { lock.awaitWhile(5_000, "captures") { true } } }
            assertEquals("Interrupted while waiting for captures", failure.message)
            assertTrue(Thread.interrupted())
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `waiting or signalling without the lock is refused`() {
        assertThrows<IllegalMonitorStateException> { lock.signal() }
        assertThrows<IllegalMonitorStateException> { lock.awaitWhile("the test") { true } }
    }
}
