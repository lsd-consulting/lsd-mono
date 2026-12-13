package io.github.lsdconsulting.lsd.mono.http4k

import io.github.lsdconsulting.lsd.mono.jvm.adapter.BodyCapture
import org.http4k.core.Body
import org.http4k.core.HttpMessage
import org.http4k.core.MemoryBody
import org.http4k.core.Request
import org.http4k.core.Response
import org.http4k.core.StreamBody
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream

/** A message with the body it now carries, and that body as the inspector shows it. */
internal class Captured<T : HttpMessage>(
    val message: T,
    val data: Any?,
)

/**
 * How http4k hands bodies over, for the inspector (see [BodyCapture] for what is shown), without
 * taking them from the app or holding them back.
 *
 * - A stream of known length up to [BodyCapture.LIMIT] is read (it is no more than it says), and
 *   the app is handed the same bytes in memory.
 * - A response stream of unknown length is passed on at once and copied as it is read, up to the
 *   limit: the reply is shown when the reader reaches its end or closes it ([capture] with a
 *   callback), so a stream that only ends once the caller reads it is never held up. One closed
 *   before its end is shown with a note of how far it was read.
 * - A request stream of unknown length is passed on unread and shown as a note, because the
 *   request is drawn before the app reads it.
 */
internal object Bodies {
    /** The request as the app will see it, and its body as drawn. Never waits on the sender. */
    fun capture(request: Request): Captured<Request> {
        val body = request.body
        val summary = summary(request, body)
        if (summary != null) return Captured(request, summary.value)
        if (body.length == null) return Captured(request, BodyCapture.unknownLength(request.header("Content-Type")))
        return readKnown(request, body) { request.body(it) }
    }

    /**
     * The response to hand on, now; [shown] gets its body as drawn, now or (for a stream of
     * unknown length) once the reader has reached its end or closed it. [shown] is called at most
     * once, and exactly once unless the stream is never read to its end or closed.
     */
    fun capture(
        response: Response,
        shown: (Any?) -> Unit,
    ): Response {
        val once = BodyCapture.Once(Calls.guard, shown)
        return try {
            val body = response.body
            val summary = summary(response, body)
            when {
                summary != null -> response.also { once(summary.value) }
                body.length == null -> response.body(StreamBody(Tee(body.stream, BodyCapture.Keeper(response.header("Content-Type"), Calls.guard, once)), null))
                else -> readKnown(response, body) { response.body(it) }.also { once(it.data) }.message
            }
        } catch (e: VirtualMachineError) {
            throw e
        } catch (e: Throwable) {
            Calls.guard.warnOnce(e)
            once(null)
            response
        }
    }

    /** What is shown without reading a stream: null when the body has to be read. */
    private fun summary(
        message: HttpMessage,
        body: Body,
    ): BodyCapture.Summary? {
        val contentType = message.header("Content-Type")
        val encoding = BodyCapture.encoding(message.header("Content-Encoding"))
        if (body is MemoryBody) {
            val view = body.payload.duplicate()
            if (view.remaining() > BodyCapture.LIMIT) return BodyCapture.Summary(BodyCapture.tooLarge(view.remaining().toLong()))
            return BodyCapture.Summary(BodyCapture.show(ByteArray(view.remaining()).also { view.get(it) }, encoding, contentType))
        }
        return BodyCapture.summary(contentType, encoding, body.length)
    }

    private fun <T : HttpMessage> readKnown(
        message: T,
        body: Body,
        rebuild: (Body) -> T,
    ): Captured<T> {
        val input = body.stream
        val head = Head()
        try {
            head.readFrom(input, BodyCapture.LIMIT + 1)
        } catch (e: IOException) {
            // Hand the app what was read and then the same failure, as if it had read it itself.
            return Captured(rebuild(StreamBody(SequenceInputStream(head.input(), Failing(e)), body.length)), null)
        }
        if (head.size() > BodyCapture.LIMIT) {
            // Longer than it said: hand on everything, show none of it.
            return Captured(rebuild(StreamBody(SequenceInputStream(head.input(), input), body.length)), BodyCapture.tooLarge(body.length))
        }
        input.close()
        val bytes = head.toByteArray()
        return Captured(rebuild(MemoryBody(bytes)), BodyCapture.show(bytes, null, message.header("Content-Type")))
    }

    /**
     * The stream the reader gets: every byte as it comes, with the first [BodyCapture.LIMIT] kept. At its end,
     * on close, or when it fails, what was kept is shown, once.
     */
    private class Tee(
        private val input: InputStream,
        private val keeper: BodyCapture.Keeper,
    ) : InputStream() {
        // A failed read shows what was read as it stands (not marked closed early), as before.
        private inline fun <T> reading(block: () -> T): T =
            try {
                block()
            } catch (e: IOException) {
                keeper.finish(closedEarly = false)
                throw e
            }

        override fun read(): Int =
            reading {
                val b = input.read()
                if (b < 0) keeper.finish(closedEarly = false) else keeper.keep(byteArrayOf(b.toByte()), 0, 1)
                b
            }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int =
            reading {
                val n = input.read(b, off, len)
                if (n < 0)
                    keeper.finish(closedEarly = false)
                else if (n > 0)
                    keeper.keep(b, off, n)
                n
            }

        override fun available(): Int = input.available()

        override fun close() {
            try {
                input.close()
            } finally {
                keeper.finish(closedEarly = true)
            }
        }
    }

    private class Head : ByteArrayOutputStream() {
        /** Read [input] until it ends or [max] bytes have been read. */
        fun readFrom(
            input: InputStream,
            max: Int,
        ) {
            val chunk = ByteArray(8192)
            while (count < max) {
                val n = input.read(chunk, 0, minOf(chunk.size, max - count))
                if (n < 0) return
                write(chunk, 0, n)
            }
        }

        fun input(): InputStream = ByteArrayInputStream(buf, 0, count)
    }

    private class Failing(
        private val failure: IOException,
    ) : InputStream() {
        override fun read(): Int = throw failure
    }
}
