package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Status
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** [ScenarioLifecycle] on its own (R3): how a scenario begins, streams and ends, and what it holds the lock for. */
@LsdTestConfig
class ScenarioLifecycleTest {
    @TempDir
    lateinit var tempDir: Path

    private val parts by lazy { ContextParts(tempDir) }

    @Test
    fun `begin registers and binds the scenario and tells the listeners`() {
        val scenario = parts.lifecycle.begin("r", "one", bindCurrentThread = true)
        try {
            assertSame(scenario, parts.scenarios.current())
            assertEquals(listOf("begun r"), parts.heard)
        } finally {
            parts.scenarios.unbindCurrentThread()
        }
    }

    @Test
    fun `a completed scenario is kept once, however often it is completed`() {
        val scenario = parts.lifecycle.begin("r", "one", bindCurrentThread = false)
        scenario.addFact("order", "1")
        parts.lifecycle.complete(scenario, "Place an order", null, Status.SUCCESS, null)
        parts.lifecycle.complete(scenario, "Again", null, Status.ERROR, null)
        assertFalse(parts.scenarios.isActive(scenario))
        assertFalse(parts.scenarios.isCompleting("r"))
        val kept = parts.reports.take("r")
        assertEquals(listOf("Place an order"), kept.map { it.title })
        assertEquals(
            "1",
            kept
                .single()
                .facts
                .single()
                .value,
        )
        assertEquals(listOf("begun r", "completed r Place an order"), parts.heard)
    }

    @Test
    fun `report writing waits for a scenario that is being completed, and only for its own report`() {
        val scenario = parts.scenarios.begin("r", "one", bindCurrentThread = false)
        synchronized(parts.lock) {
            assertTrue(parts.scenarios.remove(scenario))
            parts.scenarios.startCompleting(scenario)
        }
        synchronized(parts.lock) { parts.lifecycle.awaitCompletionsLocked("other") }
        val waiting = CountDownLatch(1)
        val done = AtomicBoolean()
        val writer =
            thread {
                synchronized(parts.lock) {
                    waiting.countDown()
                    parts.lifecycle.awaitCompletionsLocked("r")
                }
                done.set(true)
            }
        assertTrue(waiting.await(5, TimeUnit.SECONDS))
        Thread.sleep(50)
        assertFalse(done.get(), "waits while the scenario is completing")
        synchronized(parts.lock) {
            parts.scenarios.finishCompleting(scenario)
            parts.lock.signal()
        }
        writer.join(5_000)
        assertTrue(done.get())
    }

    @Test
    fun `a writer waiting for a scenario being completed is woken by its completion's own signal`() {
        val scenario = parts.scenarios.begin("r", "one", bindCurrentThread = false)
        val parked = CountDownLatch(1)
        val release = CountDownLatch(1)
        parts.lifecycle.afterLeavingRunning = {
            parked.countDown()
            check(release.await(10, TimeUnit.SECONDS))
        }
        val completer = thread { parts.lifecycle.complete(scenario, "One", null, Status.SUCCESS, null) }
        try {
            assertTrue(parked.await(5, TimeUnit.SECONDS), "the completer is parked between its two locked steps")
            val done = AtomicBoolean()
            val writer =
                thread {
                    synchronized(parts.lock) { parts.lifecycle.awaitCompletionsLocked("r") }
                    done.set(true)
                }
            assertTrue(awaitState(writer, Thread.State.WAITING), "the writer waits for the completion")
            assertFalse(done.get())
            release.countDown()
            writer.join(5_000)
            completer.join(5_000)
            assertTrue(done.get(), "the completion's signal woke the writer")
            assertEquals(listOf("One"), parts.reports.take("r").map { it.title })
        } finally {
            release.countDown()
            completer.join(5_000)
        }
    }

    /** Waits, for at most 5 s, until [thread] is in [state]; false if it never is. */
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
    fun `clear wakes a writer waiting for a completion in flight`() {
        val context = LsdContext(emptyList(), ContextParts.NotesSink(tempDir))
        val scenario = context.beginScenario(reportKey = "r", key = "one", bindCurrentThread = false)
        val parked = CountDownLatch(1)
        val release = CountDownLatch(1)
        context.afterLeavingRunning {
            parked.countDown()
            check(release.await(10, TimeUnit.SECONDS))
        }
        val completer = thread { scenario.complete("One") }
        try {
            assertTrue(parked.await(5, TimeUnit.SECONDS), "the completion is in flight")
            val waiting = CountDownLatch(1)
            val done = AtomicBoolean()
            val writer =
                thread {
                    waiting.countDown()
                    context.awaitCompletions("r")
                    done.set(true)
                }
            assertTrue(waiting.await(5, TimeUnit.SECONDS))
            assertTrue(awaitState(writer, Thread.State.WAITING), "the writer waits for the completion")
            context.clear()
            writer.join(5_000)
            assertTrue(done.get(), "clear() emptied the completing set and woke the writer")
        } finally {
            release.countDown()
            completer.join(5_000)
        }
    }

    @Test
    fun `still running scenarios are completed as warnings, under the title given or their key`() {
        val titled = parts.scenarios.begin("r", "titled", bindCurrentThread = false)
        val untitled = parts.scenarios.begin("r", "untitled", bindCurrentThread = false)
        val left = parts.scenarios.begin("r", "left", bindCurrentThread = false)
        parts.scenarios.begin("other", "elsewhere", bindCurrentThread = false)
        parts.lifecycle.completeStillRunning(
            "Report",
            "r",
            titleOf = { if (it === titled) "GET /orders" else null },
            include = { it !== left },
        )
        val kept = parts.reports.take("r")
        assertEquals(listOf("GET /orders", "untitled"), kept.map { it.title })
        assertTrue(kept.all { it.status == Status.WARN && it.description == LsdContext.NOT_COMPLETED_NOTE })
        assertFalse(parts.scenarios.isActive(untitled))
        assertTrue(parts.scenarios.isActive(left), "one the filter leaves out keeps running")
        assertEquals(2, parts.scenarios.running(null).size + parts.scenarios.running("r").size + parts.scenarios.running("other").size)
    }

    @Test
    fun `a discarded scenario is announced, one never admitted is not`() {
        val discarded = parts.scenarios.begin("r", "gone", bindCurrentThread = false)
        val unopened = parts.scenarios.begin("r", "unopened", bindCurrentThread = false)
        parts.lifecycle.discard(discarded)
        parts.lifecycle.discardUnopened(unopened)
        assertFalse(parts.scenarios.isActive(discarded))
        assertFalse(parts.scenarios.isActive(unopened))
        assertEquals(listOf("discarded gone"), parts.heard)
        assertTrue(parts.reports.take("r").isEmpty())
    }

    @Test
    fun `the default scenario is drained, not closed, when completed or discarded`() {
        val default = parts.scenarios.defaultScenario
        default.addFact("a", "1")
        parts.lifecycle.discard(default)
        assertTrue(default.isEmpty())
        default.addFact("b", "2")
        parts.lifecycle.complete(default, "Default", null, Status.SUCCESS, null)
        assertTrue(parts.scenarios.isActive(default))
        assertEquals(
            "b",
            parts.reports
                .take(null)
                .single()
                .facts
                .single()
                .key,
        )
        default.addFact("c", "3")
        parts.lifecycle.dropStrayCaptures("Report")
        assertTrue(default.isEmpty())
    }

    @Test
    fun `only a running scenario other than the default is streamed`() {
        val running = parts.scenarios.begin("r", "one", bindCurrentThread = false)
        parts.lifecycle.stream(parts.scenarios.defaultScenario, "Default")
        parts.lifecycle.stream(running, "Running")
        parts.lifecycle.discard(running)
        parts.lifecycle.stream(running, "Ended")
        assertEquals(listOf("started r Running", "discarded one"), parts.heard)
    }
}
