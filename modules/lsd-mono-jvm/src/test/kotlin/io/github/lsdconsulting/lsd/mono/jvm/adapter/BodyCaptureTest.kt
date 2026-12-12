package io.github.lsdconsulting.lsd.mono.jvm.adapter

import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

@OptIn(InternalLsdApi::class)
class BodyCaptureTest {
    private val guard = CaptureGuard("test", "io.github.lsdconsulting.lsd.mono.adaptertest.bodies")
    private val limit = BodyCapture.LIMIT

    private fun big(size: Int) = ByteArray(size) { 'x'.code.toByte() }

    private class Shown {
        val calls = mutableListOf<Pair<Any?, Boolean>>()
        val data: Any? get() = calls.single().first
        val closedEarly: Boolean get() = calls.single().second
    }

    private fun keeper(contentType: String? = "text/plain"): Pair<BodyCapture.Keeper, Shown> {
        val shown = Shown()
        return BodyCapture.Keeper(contentType, guard, BodyCapture.Once(guard) { data, early -> shown.calls += data to early }) to shown
    }

    @Test
    fun `the limit is 256 KiB`() {
        assertEquals(256 * 1024, limit)
        assertEquals(mapOf("notShown" to "larger than 256 KiB", "size" to 5L), BodyCapture.tooLarge(5))
        assertEquals(mapOf("notShown" to "larger than 256 KiB"), BodyCapture.tooLarge(null))
    }

    @Test
    fun `what is shown without reading a body`() {
        assertEquals(mapOf("stream" to "text/event-stream;charset=UTF-8"), BodyCapture.summary("text/event-stream;charset=UTF-8", "gzip", 10)?.value)
        assertTrue(BodyCapture.summary(null, null, 0L)!!.value == null, "an empty body is nothing")
        assertNull(BodyCapture.summary("text/plain", null, limit.toLong()), "a body of exactly the limit is read")
        assertEquals(BodyCapture.tooLarge(limit + 1L), BodyCapture.summary("text/plain", null, limit + 1L)?.value)
        assertEquals(mapOf("encoding" to "gzip", "size" to 10L), BodyCapture.summary(null, "gzip", 10L)?.value)
        assertEquals(mapOf("encoding" to "br"), BodyCapture.summary(null, "br", null)?.value)
        assertNull(BodyCapture.summary("application/json", null, null), "unknown length: has to be read")
        assertNull(BodyCapture.summary("application/json", null, 10L))
    }

    @Test
    fun `only an encoding that changes the bytes counts`() {
        assertNull(BodyCapture.encoding(null))
        assertNull(BodyCapture.encoding(""))
        assertNull(BodyCapture.encoding(" "))
        assertNull(BodyCapture.encoding("identity"))
        assertNull(BodyCapture.encoding("IDENTITY"))
        assertEquals("gzip", BodyCapture.encoding("gzip"))
    }

    @Test
    fun `event streams are known by their type`() {
        assertTrue(BodyCapture.isEventStream("text/event-stream"))
        assertTrue(BodyCapture.isEventStream("TEXT/EVENT-STREAM; charset=utf-8"))
        assertFalse(BodyCapture.isEventStream("text/plain"))
        assertFalse(BodyCapture.isEventStream(null))
    }

    @Test
    fun `a stream of unknown length is a note, with its type when known`() {
        assertEquals(mapOf("notShown" to "a stream of unknown length, passed on unread"), BodyCapture.unknownLength(null))
        assertEquals(
            mapOf("notShown" to "a stream of unknown length, passed on unread", "contentType" to "application/json"),
            BodyCapture.unknownLength("application/json"),
        )
    }

    @Test
    fun `bytes are shown as JSON, as text or as an encoding`() {
        assertNull(BodyCapture.show(ByteArray(0), null, "application/json"))
        assertEquals(mapOf("encoding" to "gzip", "size" to 2), BodyCapture.show(byteArrayOf(1, 2), "gzip", "application/json"))
        assertEquals(mapOf("sku" to "a"), BodyCapture.show("""{"sku":"a"}""".toByteArray(), null, "application/problem+json"))
        val broken = "{not json".toByteArray()
        assertArrayEquals(broken, BodyCapture.show(broken, null, "application/json") as ByteArray, "invalid JSON stays as it was")
        val json = """{"sku":"a"}""".toByteArray()
        assertArrayEquals(json, BodyCapture.show(json, null, "text/plain") as ByteArray, "not read as JSON unless it says so")
    }

    @Test
    fun `once shows the first time only, with whether it closed early`() {
        val seen = mutableListOf<Pair<Any?, Boolean>>()
        val once = BodyCapture.Once(guard) { data, early -> seen += data to early }
        once("first", true)
        once("second", false)
        once("third")
        assertEquals(listOf<Pair<Any?, Boolean>>("first" to true), seen)

        val plain = mutableListOf<Any?>()
        val asFunction: (Any?) -> Unit = BodyCapture.Once(guard) { plain += it }
        asFunction("a")
        asFunction("b")
        assertEquals(listOf<Any?>("a"), plain)
    }

    @Test
    fun `a failing callback never reaches the caller`() {
        val calls = AtomicInteger()
        val once =
            BodyCapture.Once(guard) { _: Any? ->
                calls.incrementAndGet()
                error("boom")
            }
        once("data")
        once("again")
        assertEquals(1, calls.get())
    }

    @Test
    fun `once is once across threads`() {
        val calls = AtomicInteger()
        val once = BodyCapture.Once(guard) { _: Any? -> calls.incrementAndGet() }
        val start = CountDownLatch(1)
        val threads = (1..16).map {
            Thread {
                start.await()
                repeat(100) { once(it) }
            }
        }
        threads.forEach { it.start() }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(1, calls.get())
    }

    @Test
    fun `a stream that ends is shown whole, up to the limit`() {
        val (keeper, shown) = keeper("application/json")
        val bytes = """{"a":1}""".toByteArray()
        keeper.keep(byteArrayOf(0, 0) + bytes, 2, bytes.size)
        keeper.finish(closedEarly = false)
        assertEquals(mapOf("a" to 1L), shown.data)
        assertFalse(shown.closedEarly)
        assertEquals(bytes.size.toLong(), keeper.total)
        keeper.finish(closedEarly = true)
        assertEquals(1, shown.calls.size, "shown once")
    }

    @Test
    fun `a stream of exactly the limit is shown, one byte more is a note`() {
        val (exact, exactShown) = keeper()
        exact.keep(big(limit), 0, limit)
        exact.finish(false)
        assertEquals(limit, (exactShown.data as ByteArray).size)

        val (over, overShown) = keeper()
        over.keep(big(limit - 1), 0, limit - 1)
        over.keep(big(2), 0, 2)
        over.finish(false)
        assertEquals(BodyCapture.tooLarge(limit + 1L), overShown.data)
        assertEquals(limit + 1L, over.total)
    }

    @Test
    fun `an empty stream shows nothing`() {
        val (keeper, shown) = keeper()
        keeper.finish(false)
        assertNull(shown.data)
    }

    @Test
    fun `a stream closed before its end says how far it got`() {
        val (short, shortShown) = keeper()
        short.keep("abc".toByteArray(), 0, 3)
        short.finish(closedEarly = true)
        val note = shortShown.data as Map<*, *>
        assertEquals("closed after 3 bytes, not read to the end", note["note"])
        assertArrayEquals("abc".toByteArray(), note["body"] as ByteArray)
        assertTrue(shortShown.closedEarly)

        val (long, longShown) = keeper()
        long.keep(big(limit + 5), 0, limit + 5)
        long.finish(closedEarly = true)
        assertEquals(mapOf("note" to "closed after ${limit + 5} bytes, not read to the end"), longShown.data)

        val (none, noneShown) = keeper()
        none.finish(closedEarly = true)
        assertEquals(mapOf("note" to "closed after 0 bytes, not read to the end"), noneShown.data)
    }
}
