package io.github.lsdconsulting.lsd.mono.jvm.adapter

import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer

@OptIn(InternalLsdApi::class)
class PayloadNameCacheTest {
    private class Ping

    private class Pong

    private class PriceChanged

    private val names = PayloadNameCache()

    private fun text(s: String) = s.toByteArray()

    @Test
    fun `a message written from one class is named by it, by its bytes alone`() {
        names.record("TEXT", text("""{"sku":"a"}"""), PriceChanged())
        assertEquals("PriceChanged", names.of("TEXT", text("""{"sku":"a"}""")))
        assertEquals("PriceChanged", names.of("TEXT", ByteBuffer.wrap(text("""{"sku":"a"}"""))))
        assertNull(names.of("TEXT", text("""{"sku":"b"}""")))
    }

    @Test
    fun `bytes written from two classes name neither, for good`() {
        val both = text("both")
        names.record("TEXT", both, Ping())
        names.record("TEXT", both, Ping())
        assertEquals("Ping", names.of("TEXT", both))
        names.record("TEXT", both, Pong())
        assertNull(names.of("TEXT", both))
        names.record("TEXT", both, Ping())
        assertNull(names.of("TEXT", both), "still ambiguous")
    }

    @Test
    fun `the same bytes as text and as binary are different messages`() {
        val same = text("same")
        names.record("Text", same, Ping())
        assertNull(names.of("Binary", same))
        names.record("Binary", same, Pong())
        assertEquals("Ping", names.of("Text", same))
        assertEquals("Pong", names.of("Binary", same))
    }

    @Test
    fun `messages up to the size limit are kept`() {
        assertEquals(64 * 1024, PayloadNameCache.MAX_BYTES)
        val largest = ByteArray(PayloadNameCache.MAX_BYTES) { 'x'.code.toByte() }
        val over = ByteArray(PayloadNameCache.MAX_BYTES + 1) { 'y'.code.toByte() }
        names.record("TEXT", largest, Ping())
        names.record("TEXT", over, Ping())
        assertEquals("Ping", names.of("TEXT", largest))
        assertNull(names.of("TEXT", over))
    }

    @Test
    fun `the least recently used message goes when the table is full`() {
        assertEquals(512, PayloadNameCache.MAX_ENTRIES)
        val first = text("first")
        names.record("TEXT", first, Ping())
        repeat(PayloadNameCache.MAX_ENTRIES - 1) { names.record("TEXT", text("filler $it"), Pong()) }
        assertEquals("Ping", names.of("TEXT", first), "a full table keeps them all")
        names.record("TEXT", text("one more"), Pong())
        assertNull(names.of("TEXT", text("filler 0")), "the least recently used goes")
        assertEquals("Ping", names.of("TEXT", first), "a name looked up is kept")
        assertEquals("Pong", names.of("TEXT", text("one more")))
    }

    @Test
    fun `a buffer is read without being moved`() {
        val buffer = ByteBuffer.wrap(text("..payload")).position(2)
        names.record("TEXT", buffer, Ping())
        assertEquals(2, buffer.position())
        assertEquals("Ping", names.of("TEXT", text("payload")), "only the remaining bytes count")
        assertEquals("Ping", names.of("TEXT", buffer))
        assertEquals(2, buffer.position())
    }

    @Test
    fun `values of no class of the app's own are not recorded`() {
        names.record("TEXT", text("plain words"), "plain words")
        assertNull(names.of("TEXT", text("plain words")))
        names.record("TEXT", text("nothing"), null)
        assertNull(names.of("TEXT", text("nothing")))
        names.record("TEXT", text("list"), listOf(1))
        assertNull(names.of("TEXT", text("list")))
    }

    @Test
    fun `only an app's own named classes have a name`() {
        assertEquals("PriceChanged", PayloadNameCache.nameOf(PriceChanged::class.java))
        assertNull(PayloadNameCache.nameOf(object {}.javaClass))
        assertNull(PayloadNameCache.nameOf(listOf(1)::class.java))
        assertNull(PayloadNameCache.nameOf(String::class.java))
        assertNull(PayloadNameCache.nameOf(Unit::class.java))
        assertNull(PayloadNameCache.nameOf(Int::class.javaPrimitiveType!!))
        assertNull(PayloadNameCache.nameOf(Array<PriceChanged>::class.java))
        assertNull(PayloadNameCache.nameOf(IntArray::class.java))
    }

    @Test
    fun `concurrent writers and readers agree`() {
        val threads =
            (0 until 8).map { t ->
                Thread {
                    repeat(200) {
                        val bytes = text("t$t-$it")
                        names.record("TEXT", bytes, if (t % 2 == 0) Ping() else Pong())
                        names.of("TEXT", bytes)
                    }
                }
            }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        // The 512 most recently used are kept, each with its own class.
        var named = 0
        for (t in 0 until 8) {
            for (i in 0 until 200) {
                val name = names.of("TEXT", text("t$t-$i")) ?: continue
                named++
                assertEquals(if (t % 2 == 0) "Ping" else "Pong", name)
            }
        }
        assertEquals(PayloadNameCache.MAX_ENTRIES, named)
    }
}
