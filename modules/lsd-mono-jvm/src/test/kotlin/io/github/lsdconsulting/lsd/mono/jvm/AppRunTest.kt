package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Status
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.report.model.StatusJson
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.concurrent.thread

/** [AppRun] on its own (R3): one admission path for request and background scenarios, and the exit report. */
@LsdTestConfig
class AppRunTest {
    @TempDir
    lateinit var tempDir: Path

    private val records = ArrayList<LogRecord>()
    private val handler =
        object : Handler() {
            override fun publish(record: LogRecord) {
                synchronized(records) { records += record }
            }

            override fun flush() = Unit

            override fun close() = Unit
        }
    private val logger = Logger.getLogger(LsdContext::class.java.name)

    @BeforeEach
    fun listen() {
        logger.addHandler(handler)
    }

    @AfterEach
    fun stopListening() {
        logger.removeHandler(handler)
    }

    /** How many times the exit-wait timeout was warned about. */
    private fun exitWaitWarnings(): Int =
        synchronized(records) { records.count { it.level == Level.WARNING && it.message.contains("waited") && it.message.contains("at exit") } }

    @Test
    fun `with app mode off nothing is begun`() {
        val parts = ContextParts(tempDir, appOn = false)
        assertNull(parts.run.begin("GET /orders"))
        assertNull(parts.run.idle.target())
        assertTrue(parts.scenarios.isEmpty())
        assertTrue(parts.heard.isEmpty())
    }

    @Test
    fun `a request scenario is admitted, titled and streamed, unbound and not a background one`() {
        val parts = ContextParts(tempDir, appOn = true)
        val scenario = checkNotNull(parts.run.begin("GET /orders"))
        assertEquals(AppMode.REPORT_KEY, scenario.reportKey)
        assertFalse(scenario.background)
        assertFalse(scenario.key.startsWith(IdleCaptures.KEY_PREFIX))
        assertNull(parts.scenarios.current(), "not bound to the calling thread")
        assertTrue(parts.run.reportOpen)
        assertEquals(listOf("title lsd-app-mode Shop", "started lsd-app-mode GET /orders"), parts.heard)
    }

    @Test
    fun `a background scenario goes through the same admission, flagged as background`() {
        val parts = ContextParts(tempDir, appOn = true)
        val background = checkNotNull(parts.run.idle.target())
        assertTrue(background.background)
        assertTrue(background.key.startsWith(IdleCaptures.KEY_PREFIX))
        assertSame(background, parts.run.idle.target(), "the next capture fills the same one")
        assertEquals(listOf("title lsd-app-mode Shop", "started lsd-app-mode ${IdleCaptures.TITLE}"), parts.heard)
    }

    @Test
    fun `the exit report completes what is still running, and the run then refuses new scenarios`() {
        val parts = ContextParts(tempDir, appOn = true)
        parts.run.begin("GET /slow")
        parts.run.idle.target()
        parts.run.finish()
        val report = parts.sink.reports.single()
        assertEquals("Shop", report.title)
        val byTitle = report.scenarios.associateBy { it.title }
        assertEquals(StatusJson.WARN, byTitle.getValue("GET /slow").status)
        assertEquals(StatusJson.SUCCESS, byTitle.getValue(IdleCaptures.TITLE).status)
        assertFalse(parts.run.reportOpen)

        val heard = parts.heard.size
        assertNull(parts.run.begin("GET /late"))
        assertNull(parts.run.idle.target())
        assertTrue(parts.scenarios.isEmpty(), "the refused scenario is discarded unopened")
        assertEquals(heard, parts.heard.size, "and never reaches a listener")

        parts.run.finish()
        assertEquals(1, parts.sink.reports.size, "an app run has one report")
    }

    @Test
    fun `an exit with nothing to write still finishes the stream`() {
        val parts = ContextParts(tempDir, appOn = true)
        parts.lifecycle.discard(checkNotNull(parts.run.begin("GET /orders")))
        parts.run.finish()
        assertTrue(parts.sink.reports.isEmpty())
        assertEquals("written lsd-app-mode", parts.heard.last())
    }

    @Test
    fun `over the limit, a background scenario is dropped first and the note says so`() {
        val parts = ContextParts(tempDir, appOn = true)
        parts.app.maxScenarios = 2
        parts.run.idle.target()
        listOf("GET /a", "GET /b").forEach { title ->
            val scenario = parts.run.begin(title)!!
            parts.lifecycle.complete(scenario, title, null, Status.SUCCESS, null)
        }
        parts.run.finish()
        assertEquals(
            listOf("1 earlier background scenario not kept", "GET /a", "GET /b"),
            parts.sink.reports
                .single()
                .scenarios
                .map { it.title },
        )
    }

    @Test
    fun `the exit waits for a background adder only as long as it is allowed`() {
        val parts = ContextParts(tempDir, appOn = true)
        parts.run.idleExitWaitMillis = 50
        val background = parts.run.idle.target()!!
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val adder =
            thread {
                parts.run.idle.adding(background) {
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    true
                }
            }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val started = System.nanoTime()
            parts.run.finish()
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 5_000)
            assertEquals(
                listOf(IdleCaptures.TITLE),
                parts.sink.reports
                    .single()
                    .scenarios
                    .map { it.title },
            )
            assertEquals(1, exitWaitWarnings(), "the timeout is warned about once")
        } finally {
            release.countDown()
            adder.join(5_000)
        }
    }

    @Test
    fun `the exit wait ends as soon as the last adder is done`() {
        val parts = ContextParts(tempDir, appOn = true)
        parts.run.idleExitWaitMillis = 10_000
        val background = parts.run.idle.target()!!
        val entered = CountDownLatch(1)
        val adder =
            thread {
                parts.run.idle.adding(background) {
                    entered.countDown()
                    Thread.sleep(100)
                    true
                }
            }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val started = System.nanoTime()
        parts.run.finish()
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 5_000, "woken by the adder, not the deadline")
        adder.join(5_000)
        assertEquals(
            StatusJson.SUCCESS,
            parts.sink.reports
                .single()
                .scenarios
                .single()
                .status,
        )
        assertEquals(0, exitWaitWarnings(), "no timeout, so no warning")
    }

    @Test
    fun `reset forgets the run, so a new one can begin`() {
        val parts = ContextParts(tempDir, appOn = true)
        parts.run.begin("GET /a")
        parts.run.finish()
        parts.run.reset()
        assertNotNull(parts.run.begin("GET /b"))
        assertNotNull(parts.run.idle.target())
    }
}
