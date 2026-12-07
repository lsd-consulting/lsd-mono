package io.github.lsdconsulting.lsd.mono.jvm.live

import io.github.lsdconsulting.lsd.mono.jvm.domain.Scenario
import io.github.lsdconsulting.lsd.mono.jvm.report.ReportJsonMapper
import io.github.lsdconsulting.lsd.mono.report.model.testing.Json
import io.github.lsdconsulting.lsd.mono.report.model.testing.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The shutdown hook that finishes a report left open when the JVM exits: when it is there, what it does, and that it never gets in the way. */
class LiveExitHookTest {
    private val ids = AtomicInteger()
    private val warnings = CopyOnWriteArrayList<String>()

    /** Hooks that are only recorded, so the test JVM's own are not used. */
    private class RecordedHooks : LiveExitHooks {
        val added = CopyOnWriteArrayList<Thread>()
        val removed = CopyOnWriteArrayList<Thread>()
        val registered: List<Thread> get() = added.filter { it !in removed }

        override fun add(hook: Thread) {
            added.add(hook)
        }

        override fun remove(hook: Thread) {
            removed.add(hook)
        }
    }

    private fun capture(
        url: String?,
        hooks: LiveExitHooks,
        flushTimeout: Duration = Duration.ofSeconds(5),
    ) = capture({ url }, hooks, flushTimeout)

    private fun capture(
        url: () -> String?,
        hooks: LiveExitHooks,
        flushTimeout: Duration = Duration.ofSeconds(5),
        connector: LiveConnector = JdkLiveConnector(Duration.ofSeconds(30)),
    ) = LiveCapture(
        LiveFrames(ReportJsonMapper { "id${ids.incrementAndGet()}" }),
        url = url,
        connector = connector,
        flushTimeout = flushTimeout,
        exitHooks = hooks,
        warn = warnings::add,
    )

    /** Answers `stored` (and closes 1000) [delayMs] after each `report.done`, as a slow LSD Studio would. */
    private class SlowStudio(
        private val delayMs: Long,
    ) : LiveConnector,
        AutoCloseable {
        private val scheduler = Executors.newSingleThreadScheduledExecutor { task -> Thread(task).apply { isDaemon = true } }

        override fun connect(
            uri: URI,
            onText: (String) -> Unit,
            onClose: (Int) -> Unit,
        ): LiveSocket =
            object : LiveSocket {
                override fun send(text: String) {
                    if (text == LiveFrames.DONE) {
                        scheduler.schedule(
                            {
                                onText("{\"type\":\"stored\",\"reportId\":\"r1\"}")
                                onClose(1000)
                            },
                            delayMs,
                            TimeUnit.MILLISECONDS,
                        )
                    }
                }

                override fun close() {}

                override fun abort() {}
            }

        override fun close() {
            scheduler.shutdownNow()
        }
    }

    private fun millis(since: Long) = Duration.ofNanos(System.nanoTime() - since).toMillis()

    private fun types(frames: List<String>): List<String?> = frames.map { (Json.parse(it) as JsonObject).string("type") }

    private fun eventually(check: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (!check() && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(check())
    }

    private val nothingYet: (String) -> Scenario? = { null }

    @Test
    fun `with no URL there is no hook, and running one would do nothing`() {
        TestStudio().use { studio ->
            val hooks = RecordedHooks()
            val live = capture(url = null, hooks)
            live.begun("a")
            live.started("a", Any(), "Quiet", nothingYet)
            live.written("a")
            assertEquals(emptyList<Thread>(), hooks.added)
            live.flushOnExit()
            Thread.sleep(100)
            assertEquals(0, studio.connections.get())
            assertEquals(0, live.mostWorkerThreads)
        }
    }

    @Test
    fun `a blank URL is the same as none`() {
        val hooks = RecordedHooks()
        val live = capture(url = "  ", hooks)
        live.begun("a")
        assertEquals(emptyList<Thread>(), hooks.added)
    }

    @Test
    fun `the hook is registered once for any number of open reports, and goes when the last is written`() {
        TestStudio().use { studio ->
            val hooks = RecordedHooks()
            val live = capture(studio.url, hooks)
            live.begun("a")
            live.begun("a")
            live.begun("b")
            assertEquals(1, hooks.added.size)
            assertTrue(live.exitHookRegistered)
            live.written("a")
            assertTrue(live.exitHookRegistered, "b is still open")
            assertEquals(emptyList<Thread>(), hooks.removed)
            live.written("b")
            assertFalse(live.exitHookRegistered)
            assertEquals(hooks.added, hooks.removed)
            live.written("b")
            assertEquals(1, hooks.removed.size, "nothing to remove twice")
        }
    }

    @Test
    fun `a report that begins after the last was written registers the hook again`() {
        TestStudio().use { studio ->
            val hooks = RecordedHooks()
            val live = capture(studio.url, hooks)
            live.begun("a")
            live.written("a")
            live.begun("a")
            assertEquals(2, hooks.added.size)
            assertEquals(1, hooks.registered.size)
            live.written("a")
            assertEquals(emptyList<Thread>(), hooks.registered)
        }
    }

    @Test
    fun `the hook sends what is queued and then report done, and the report is not finished again`() {
        TestStudio().use { studio ->
            val hooks = RecordedHooks()
            val live = capture(studio.url, hooks)
            live.begun("a")
            val hook = hooks.registered.single()
            assertEquals(ExitHookRegistration.NAME, hook.name)
            hook.run()
            assertTrue(studio.awaitClosed())
            assertEquals(listOf("hello", "report.done"), types(studio.frames))
            assertEquals(1, studio.replies.count { (Json.parse(it) as JsonObject).string("type") == "stored" })
            // The test's own thread writes the report afterwards: nothing more goes.
            live.written("a")
            live.flushOnExit()
            Thread.sleep(100)
            assertEquals(listOf("hello", "report.done"), types(studio.frames))
            assertEquals(1, studio.connections.get())
        }
    }

    @Test
    fun `a report written normally is not finished by the hook`() {
        TestStudio().use { studio ->
            val hooks = RecordedHooks()
            val live = capture(studio.url, hooks)
            live.begun("a")
            val hook = hooks.added.single()
            live.written("a")
            assertTrue(studio.awaitClosed())
            hook.run()
            Thread.sleep(100)
            assertEquals(listOf("hello", "report.done"), types(studio.frames))
        }
    }

    @Test
    fun `the report is finished once however the hook and the writer race`() {
        repeat(20) {
            TestStudio().use { studio ->
                val hooks = RecordedHooks()
                val live = capture(studio.url, hooks)
                live.begun("a")
                val hook = hooks.added.single()
                val go = CountDownLatch(1)
                val exit = Thread {
                    go.await()
                    hook.run()
                }.apply { start() }
                val writer = Thread {
                    go.await()
                    live.written("a")
                }.apply { start() }
                go.countDown()
                exit.join(10_000)
                writer.join(10_000)
                assertTrue(studio.awaitClosed())
                assertEquals(1, types(studio.frames).count { it == "report.done" })
            }
        }
    }

    @Test
    fun `every open report is finished, within one timeout between them`() {
        TestStudio().use { studio ->
            val hooks = RecordedHooks()
            val live = capture(studio.url, hooks)
            live.begun("a")
            live.begun("b")
            hooks.registered.single().run()
            eventually { types(studio.frames).count { it == "report.done" } == 2 }
            assertEquals(2, studio.connections.get())
        }
    }

    @Test
    fun `a stalled LSD Studio holds the exit up for one timeout at most`() {
        TestStudio(TestStudio.Mode.STALLS).use { studio ->
            val hooks = RecordedHooks()
            val live = capture(studio.url, hooks, flushTimeout = Duration.ofMillis(500))
            live.begun("a")
            live.begun("b")
            live.begun("c")
            val started = System.nanoTime()
            hooks.registered.single().run()
            val ms = millis(started)
            assertTrue(ms < 1_500, "took ${ms}ms")
            assertTrue(ms >= 400, "waited for its timeout: ${ms}ms")
        }
    }

    @Test
    fun `reports that each answer within the timeout, but not all together, share one timeout`() {
        // The one worker finishes them in turn, each answered 900 ms after its report.done: the second
        // would be stored at 1.8 s, and the exit must not wait for that.
        SlowStudio(delayMs = 900).use { studio ->
            val hooks = RecordedHooks()
            val live = capture({ "ws://studio/ws/captures" }, hooks, flushTimeout = Duration.ofMillis(1_000), connector = studio)
            live.begun("a")
            live.begun("b")
            val started = System.nanoTime()
            hooks.registered.single().run()
            val ms = millis(started)
            assertTrue(ms >= 800, "waited for the first: ${ms}ms")
            assertTrue(ms < 1_500, "took ${ms}ms, not one shared timeout")
        }
    }

    @Test
    fun `no report opens once the hook has run, so none is left without its report done`() {
        TestStudio().use { studio ->
            val hooks = RecordedHooks()
            val live = capture(studio.url, hooks)
            live.begun("a")
            live.flushOnExit()
            assertTrue(studio.awaitClosed())
            live.begun("a")
            live.begun("b")
            live.started("a", Any(), "Late", nothingYet)
            Thread.sleep(200)
            assertEquals(1, studio.connections.get())
            assertEquals(listOf("hello", "report.done"), types(studio.frames))
            assertEquals(0, live.runningCount)
        }
    }

    @Test
    fun `a report that opens just as the hook runs is finished, not left open`() {
        TestStudio().use { studio ->
            val hooks = RecordedHooks()
            lateinit var live: LiveCapture
            // The URL is read after stream() has checked for the exit and before it adds the stream.
            live = capture({ live.flushOnExit().let { studio.url } }, hooks)
            live.begun("a")
            assertTrue(studio.awaitClosed())
            assertEquals(listOf("hello", "report.done"), types(studio.frames))
            assertEquals(1, studio.connections.get())
        }
    }

    @Test
    fun `the hook waits for a report that is already being written, within the same timeout`() {
        TestStudio(TestStudio.Mode.STALLS).use { studio ->
            val hooks = RecordedHooks()
            val live = capture(studio.url, hooks, flushTimeout = Duration.ofMillis(800))
            live.begun("a")
            val writer = Thread { live.written("a") }.apply { start() }
            eventually { live.finishingCount == 1 }
            // The report is out of the map but not stored yet: the JVM's hook must still be registered, and be the one that runs.
            assertTrue(live.exitHookRegistered)
            val hook = hooks.registered.single()
            val started = System.nanoTime()
            hook.run()
            val ms = millis(started)
            writer.join(10_000)
            // written() gives up at 800 ms; the hook has waited for that, not returned at once.
            assertTrue(ms >= 300, "returned at once: ${ms}ms")
            assertTrue(ms < 1_600, "took ${ms}ms")
            assertEquals(0, live.finishingCount)
            assertFalse(live.exitHookRegistered, "gone once the report is finished")
            assertEquals(hooks.added, hooks.removed)
        }
    }

    @Test
    fun `a scenario still running is let go of by the hook, and a late start does not bring it back`() {
        TestStudio().use { studio ->
            val hooks = RecordedHooks()
            val live = capture(studio.url, hooks)
            live.started("a", Any(), "Running", nothingYet)
            assertEquals(1, live.runningCount)
            live.flushOnExit()
            assertEquals(0, live.runningCount)
            live.started("a", Any(), "Too late", nothingYet)
            assertEquals(0, live.runningCount)
        }
    }

    @Test
    fun `a scenario added between finding the stream and the hook running is let go of`() {
        TestStudio().use { studio ->
            val hooks = RecordedHooks()
            val live = capture(studio.url, hooks)
            live.afterStreamLookup = { live.flushOnExit() }
            live.started("a", Any(), "In the window", nothingYet)
            assertEquals(0, live.runningCount)
        }
    }

    @Test
    fun `when live capture went off, the hook leaves the other reports alone instead of waiting for them`() {
        TestStudio(TestStudio.Mode.STALLS).use { studio ->
            val hooks = RecordedHooks()
            val live = capture(studio.url, hooks, flushTimeout = Duration.ofMillis(400))
            live.begun("a")
            live.begun("b")
            live.written("a") // times out: off for the rest of the run, though b's stream is still open
            assertTrue(live.off)
            val started = System.nanoTime()
            live.flushOnExit()
            val ms = millis(started)
            assertTrue(ms < 150, "waited ${ms}ms")
        }
    }

    @Test
    fun `the registration follows what is wanted`() {
        val hooks = RecordedHooks()
        var wanted = false
        val registration = ExitHookRegistration(hooks, { wanted }, {})
        registration.sync()
        assertFalse(registration.registered)
        wanted = true
        registration.sync()
        registration.sync()
        assertTrue(registration.registered)
        assertEquals(1, hooks.added.size)
        wanted = false
        registration.sync()
        assertFalse(registration.registered)
        assertEquals(hooks.added, hooks.removed)
    }

    @Test
    fun `an unreachable LSD Studio turns live capture off, and the hook goes with it`() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val hooks = RecordedHooks()
        val live = capture("ws://127.0.0.1:$port/ws/captures", hooks)
        live.begun("a")
        eventually { live.off }
        eventually { !live.exitHookRegistered }
        assertEquals(hooks.added, hooks.removed)
        val started = System.nanoTime()
        live.flushOnExit()
        assertTrue(Duration.ofNanos(System.nanoTime() - started).toMillis() < 1_000)
    }

    @Test
    fun `a stream that has stopped is left alone by the hook`() {
        TestStudio(TestStudio.Mode.UNSUPPORTED_MAJOR).use { studio ->
            val hooks = RecordedHooks()
            val live = capture(studio.url, hooks)
            live.begun("a")
            assertTrue(studio.awaitClosed())
            Thread.sleep(100)
            live.flushOnExit()
            Thread.sleep(100)
            assertEquals(listOf("hello"), types(studio.frames))
        }
    }

    @Test
    fun `a JVM that is already shutting down, or will not take a hook, does not fail the test`() {
        TestStudio().use { studio ->
            for (failure in listOf<() -> Nothing>({ throw IllegalStateException("Shutdown in progress") }, { throw SecurityException("no") })) {
                val live =
                    capture(
                        studio.url,
                        object : LiveExitHooks {
                            override fun add(hook: Thread) = failure()

                            override fun remove(hook: Thread) = failure()
                        },
                    )
                live.begun("a")
                assertFalse(live.exitHookRegistered)
                live.written("a")
            }
            assertEquals(emptyList<String>(), warnings)
        }
    }

    @Test
    fun `by default the hook is the JVM's own, taken out again when the report is written`() {
        TestStudio().use { studio ->
            val live =
                LiveCapture(
                    LiveFrames(ReportJsonMapper { "id${ids.incrementAndGet()}" }),
                    url = { studio.url },
                    connector = JdkLiveConnector(Duration.ofSeconds(30)),
                )
            live.begun("a")
            assertTrue(live.exitHookRegistered)
            live.written("a")
            assertFalse(live.exitHookRegistered)
            assertTrue(studio.awaitClosed(5))
            assertEquals(listOf("hello", "report.done"), types(studio.frames))
        }
    }
}
