package io.github.lsdconsulting.lsd.mono.jvm.adapter

import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import io.github.lsdconsulting.lsd.mono.jvm.LsdHeaders
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CancellationException
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

@OptIn(InternalLsdApi::class)
class CallIdsTest {
    private val loggerName = "io.github.lsdconsulting.lsd.mono.adaptertest"
    private val logger = Logger.getLogger(loggerName)
    private val records = mutableListOf<LogRecord>()
    private val handler =
        object : Handler() {
            override fun publish(record: LogRecord) {
                synchronized(records) { records += record }
            }

            override fun flush() = Unit

            override fun close() = Unit
        }

    init {
        logger.level = Level.ALL
        logger.addHandler(handler)
    }

    @AfterEach
    fun detach() {
        logger.removeHandler(handler)
        Thread.interrupted()
    }

    @Test
    fun `ids are 16 hex digits and fresh each time`() {
        val ids = (1..1000).map { CallIds.newId() }
        assertTrue(ids.all { it.matches(Regex("[0-9a-f]{16}")) }, ids.take(5).toString())
        assertEquals(1000, ids.toSet().size)
    }

    @Test
    fun `our own headers are known by their prefix, in any case`() {
        for (name in listOf(LsdHeaders.SCENARIO, LsdHeaders.CALLER, LsdHeaders.CALL, LsdHeaders.PARENT_SPAN, "LSD-Call", "lsd-")) {
            assertTrue(CallIds.isOwnHeader(name), name)
        }
        for (name in listOf("Content-Type", "x-lsd-call", "lsd", "")) assertFalse(CallIds.isOwnHeader(name), name)
        assertEquals("lsd-call", LsdHeaders.CALL)
    }

    @Test
    fun `labels and statuses read as on the diagram`() {
        assertEquals("201 Created", CallIds.statusLabel(201, "Created"))
        assertEquals("599", CallIds.statusLabel(599, ""))
        assertEquals("599", CallIds.statusLabel(599, " "))
        assertEquals("599", CallIds.statusLabel(599, null))
        assertEquals("GET /", CallIds.label("GET", "", ""))
        assertEquals("GET /a?b=1", CallIds.label("GET", "/a", "b=1"))
        assertEquals("POST /orders", CallIds.label("POST", "/orders", ""))
        assertEquals("jvm", CallIds.SOURCE)
        assertEquals("Client", CallIds.DEFAULT_CLIENT)
        assertEquals("App", CallIds.DEFAULT_APP)
    }

    @Test
    fun `elapsed time is in fractional milliseconds`() {
        val t0 = System.nanoTime() - 2_500_000
        val ms = CallIds.elapsedMs(t0)
        assertTrue(ms >= 2.5 && ms < 10_000, "$ms")
    }

    @Test
    fun `a failure gives the fallback, warned about once and then at debug`() {
        val guard = CaptureGuard("test", loggerName)
        assertEquals("ok", guard.guarded("fallback") { "ok" })
        assertEquals("fallback", guard.guarded("fallback") { error("one") })
        assertNull(guard.guarded<String?>(null) { throw IllegalArgumentException("two") })
        val levels = synchronized(records) { records.map { it.level } }
        assertEquals(listOf(Level.WARNING, Level.FINE), levels)
        assertEquals("lsd-mono test capture failed; the event is left out of the diagram", records[0].message)
        assertEquals("one", records[0].thrown.message)
        assertEquals("lsd-mono test capture failed", records[1].message)
    }

    @Test
    fun `each guard warns once of its own`() {
        CaptureGuard("a", loggerName).warnOnce(IllegalStateException("a"))
        CaptureGuard("b", loggerName).warnOnce(IllegalStateException("b"))
        assertEquals(listOf(Level.WARNING, Level.WARNING), synchronized(records) { records.map { it.level } })
    }

    @Test
    fun `a virtual machine error is never swallowed`() {
        val guard = CaptureGuard("test", loggerName)
        val oom = OutOfMemoryError("full")
        assertSame(oom, assertThrows(OutOfMemoryError::class.java) { guard.guarded(Unit) { throw oom } })
        assertTrue(records.isEmpty())
    }

    @Test
    fun `a swallowed interrupt leaves the thread marked`() {
        val guard = CaptureGuard("test", loggerName)
        assertEquals(0, guard.guarded(0) { throw InterruptedException("stop") })
        assertTrue(Thread.interrupted(), "still interrupted")
    }

    @Test
    fun `cancellation is rethrown only when asked`() {
        val cancelled = CancellationException("cancelled")
        val ktor = CaptureGuard("ktor", loggerName, rethrowCancellation = true)
        assertSame(cancelled, assertThrows(CancellationException::class.java) { ktor.guarded(Unit) { throw cancelled } })
        assertTrue(records.isEmpty(), "not a capture failure")
        val other = CaptureGuard("http4k", loggerName)
        assertEquals("fallback", other.guarded("fallback") { throw cancelled })
        assertEquals(1, records.size)
    }

    @Test
    fun `concurrent failures warn once`() {
        val guard = CaptureGuard("test", loggerName)
        val threads = (1..16).map { Thread { repeat(50) { guard.guarded(Unit) { error("boom") } } } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        val levels = synchronized(records) { records.map { it.level } }
        assertEquals(1, levels.count { it == Level.WARNING })
        assertEquals(16 * 50 - 1, levels.count { it == Level.FINE })
    }
}
