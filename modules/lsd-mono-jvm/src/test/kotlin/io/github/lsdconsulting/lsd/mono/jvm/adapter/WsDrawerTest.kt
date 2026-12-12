package io.github.lsdconsulting.lsd.mono.jvm.adapter

import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import io.github.lsdconsulting.lsd.mono.jvm.LsdContext
import io.github.lsdconsulting.lsd.mono.jvm.LsdScenario
import io.github.lsdconsulting.lsd.mono.jvm.domain.Message
import io.github.lsdconsulting.lsd.mono.jvm.domain.Note
import io.github.lsdconsulting.lsd.mono.jvm.domain.SequenceEvent
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@LsdTestConfig
@OptIn(InternalLsdApi::class)
class WsDrawerTest {
    private val guard = CaptureGuard("test", "io.github.lsdconsulting.lsd.mono.adaptertest.ws")
    private val scenario: LsdScenario = LsdContext().beginScenario(bindCurrentThread = false)

    private fun events(): List<SequenceEvent> = scenario.close().second

    private fun labels(events: List<SequenceEvent>) =
        events.map {
            when (it) {
                is Message -> it.label
                is Note -> "note: ${it.text}"
                else -> it.toString()
            }
        }

    private fun drawer(
        shown: Int = 20,
        live: () -> Boolean = { true },
    ) = WsDrawer(scenario, "App", shown, guard, live)

    @Test
    fun `messages are drawn up to the cap and the rest counted when it closes`() {
        val ws = drawer(shown = 2)
        val ids = (1..5).map { n -> ws.message("Client", "App") { "m$n" to null } }
        assertEquals(2, ids.filterNotNull().size)
        assertTrue(ids.filterNotNull().all { it.matches(Regex("[0-9a-f]{16}")) })
        assertEquals(listOf(null, null, null), ids.drop(2))
        assertTrue(ws.close("Client", "App", "close 1000 bye"))
        assertEquals(listOf("m1", "m2", "note: … 3 more WebSocket messages not drawn", "close 1000 bye"), labels(events()))
    }

    @Test
    fun `one message left out is counted in the singular`() {
        val ws = drawer(shown = 0)
        assertNull(ws.arrow("Client", "App", "text message", null))
        ws.close("App", "Client", "close")
        assertEquals(listOf("note: … 1 more WebSocket message not drawn", "close"), labels(events()))
    }

    @Test
    fun `a message over the cap is never described`() {
        val ws = drawer(shown = 1)
        val described = AtomicInteger()
        repeat(3) {
            ws.message("Client", "App") {
                described.incrementAndGet()
                "m" to null
            }
        }
        assertEquals(1, described.get())
    }

    @Test
    fun `a drawn message carries its id, data, status and source`() {
        val ws = drawer()
        val id = ws.arrow("Client", "App", "SEND /orders", mapOf("sku" to "a"), status = "warn")
        val message = events().single() as Message
        assertEquals("SEND /orders", message.label)
        assertEquals(mapOf("sku" to "a"), message.data)
        assertEquals("warn", message.status)
        assertEquals("jvm", message.source)
        assertNotNull(id)
    }

    @Test
    fun `the close is drawn once, and nothing after it`() {
        val ws = drawer()
        assertFalse(ws.isClosed)
        assertTrue(ws.close("Client", "App", "close 1000 bye"))
        assertTrue(ws.isClosed)
        assertFalse(ws.close("App", "Client", "close 1001"))
        assertNull(ws.arrow("Client", "App", "late", null))
        ws.error("App", "Client", IllegalStateException("late"))
        assertEquals(listOf("close 1000 bye"), labels(events()))
    }

    @Test
    fun `the close is drawn once across threads`() {
        val ws = drawer()
        val start = CountDownLatch(1)
        val won = AtomicInteger()
        val threads = (1..16).map {
            Thread {
                start.await()
                if (ws.close("Client", "App", "close")) won.incrementAndGet()
            }
        }
        threads.forEach { it.start() }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(1, won.get())
        assertEquals(listOf("close"), labels(events()))
    }

    @Test
    fun `an error is drawn as an error arrow`() {
        val ws = drawer()
        ws.error("App", "Client", IllegalStateException("boom"))
        val message = events().single() as Message
        assertEquals("IllegalStateException", message.label)
        assertEquals("error", message.status)
        assertEquals("java.lang.IllegalStateException: boom", message.data)
    }

    @Test
    fun `nothing is drawn once the scenario is no longer live, but the close is still taken`() {
        val live = AtomicBoolean(true)
        val ws = drawer(shown = 0) { live.get() }
        ws.arrow("Client", "App", "skipped", null)
        live.set(false)
        assertNull(ws.arrow("Client", "App", "late", null))
        ws.error("App", "Client", IllegalStateException("late"))
        assertTrue(ws.close("Client", "App", "close"), "the close is taken")
        assertFalse(ws.close("Client", "App", "close"))
        assertEquals(emptyList<String>(), labels(events()))
    }

    @Test
    fun `a failure to describe a message leaves it out`() {
        val ws = drawer()
        assertNull(ws.message("Client", "App") { error("boom") })
        ws.arrow("Client", "App", "next", null)
        assertEquals(listOf("next"), labels(events()))
    }

    @Test
    fun `close labels`() {
        assertEquals("close", WsDrawer.closeLabel(null, "ignored"))
        assertEquals("close 1000", WsDrawer.closeLabel(1000, null))
        assertEquals("close 1000", WsDrawer.closeLabel(1000, " "))
        assertEquals("close 1001 GOING_AWAY", WsDrawer.closeLabel(1001, "GOING_AWAY"))
        assertEquals("close 4000 sold out", WsDrawer.closeLabel(4000, "sold out"))
    }

    @Test
    fun `labels and what the popup shows`() {
        assertEquals("text message", WsDrawer.TEXT_LABEL)
        assertEquals(20, WsDrawer.DEFAULT_MESSAGES_SHOWN)
        assertEquals("binary (3 bytes)", WsDrawer.binaryLabel(3))
        assertNull(WsDrawer.text(ByteArray(0)))
        assertEquals(mapOf("sku" to "a"), WsDrawer.text("""{"sku":"a"}""".toByteArray()))
        assertArrayEquals("hello".toByteArray(), WsDrawer.text("hello".toByteArray()) as ByteArray)
        val limit = BodyCapture.LIMIT
        assertEquals(mapOf("notShown" to "larger than 256 KiB", "size" to limit + 1), WsDrawer.text(ByteArray(limit + 1)))
        assertEquals(mapOf("notShown" to "larger than 256 KiB", "size" to 7), WsDrawer.tooLarge(7))
        assertEquals("read", WsDrawer.text(ByteArray(limit)) { "read" }, "exactly the limit is read")
        assertEquals("custom", WsDrawer.text("x".toByteArray()) { "custom" })
    }

    @Test
    fun `no message or error is drawn after the close, even from other threads`() {
        repeat(300) { round ->
            val scenario = LsdContext().beginScenario(bindCurrentThread = false)
            val ws = WsDrawer(scenario, "App", 10_000, guard)
            val start = CountDownLatch(1)
            val senders =
                (1..3).map { t ->
                    Thread {
                        start.await()
                        repeat(20) { n ->
                            ws.arrow("Client", "App", "s$t-m$n", null)
                            if (n % 5 == 0) ws.error("App", "Client", IllegalStateException("e"))
                        }
                    }
                }
            val closer = Thread {
                start.await()
                ws.close("Client", "App", "close 1000 bye")
            }
            (senders + closer).forEach { it.start() }
            start.countDown()
            (senders + closer).forEach { it.join() }
            val labels = labels(scenario.close().second)
            val close = labels.indexOf("close 1000 bye")
            assertTrue(close >= 0, "round $round: the close is drawn: $labels")
            assertEquals(labels.size - 1, close, "round $round: nothing after the close: $labels")
        }
    }

    @Test
    fun `the skipped count stops at the largest int`() {
        val ws = drawer(shown = 0)
        val skipped = WsDrawer::class.java.getDeclaredField("skipped").apply { isAccessible = true }
        skipped.setInt(ws, Int.MAX_VALUE - 1)
        repeat(3) { ws.arrow("Client", "App", "over", null) }
        assertEquals(Int.MAX_VALUE, skipped.getInt(ws), "never wraps")
        ws.close("Client", "App", "close")
        assertEquals(listOf("note: … 2147483647 more WebSocket messages not drawn", "close"), labels(events()))
    }
}
