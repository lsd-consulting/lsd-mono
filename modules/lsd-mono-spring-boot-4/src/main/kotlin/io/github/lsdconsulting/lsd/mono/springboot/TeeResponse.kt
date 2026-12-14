package io.github.lsdconsulting.lsd.mono.springboot

import io.github.lsdconsulting.lsd.mono.jvm.adapter.BodyCapture
import io.github.lsdconsulting.lsd.mono.springboot.SpringScenarios.guarded
import jakarta.servlet.ServletOutputStream
import jakarta.servlet.WriteListener
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpServletResponseWrapper
import java.io.PrintWriter
import java.io.Writer

/**
 * The response, written through to the client as the app writes it, with the first [Bodies.LIMIT]
 * bytes copied (an event stream is only counted, with its first few events). It notes a
 * `sendError`, so the reply can wait for the error page.
 */
internal class TeeResponse(
    response: HttpServletResponse,
) : HttpServletResponseWrapper(response) {
    private val head = java.io.ByteArrayOutputStream()
    private var overflowed = false
    private val sse = SseTap()
    private var stream: ServletOutputStream? = null
    private var writer: PrintWriter? = null

    @Volatile var errorSent: Boolean = false
        private set

    private val streaming: Boolean get() = BodyCapture.isEventStream(contentType)

    /** The body as it should be drawn. */
    fun body(): Any? {
        if (streaming) return sse.summary()
        val bytes = synchronized(head) { head.toByteArray() }
        return if (overflowed) Bodies.head(bytes, contentType) else Bodies.read(bytes, contentType)
    }

    private fun copy(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ) = guarded(Unit) {
        if (streaming) {
            sse.copy(bytes, offset, length)
            return@guarded
        }
        synchronized(head) {
            val take = minOf(length, Bodies.LIMIT - head.size())
            if (take > 0) head.write(bytes, offset, take)
            if (take < length) overflowed = true
        }
    }

    override fun getOutputStream(): ServletOutputStream {
        stream?.let { return it }
        val delegate = super.getOutputStream()
        return object : ServletOutputStream() {
            override fun write(b: Int) {
                delegate.write(b)
                copy(byteArrayOf(b.toByte()), 0, 1)
            }

            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) {
                delegate.write(b, off, len)
                copy(b, off, len)
            }

            override fun flush() = delegate.flush()

            override fun close() = delegate.close()

            override fun isReady(): Boolean = delegate.isReady

            override fun setWriteListener(listener: WriteListener) = delegate.setWriteListener(listener)
        }.also { stream = it }
    }

    override fun getWriter(): PrintWriter {
        writer?.let { return it }
        // The container's own writer buffers, encodes and flushes; what it is given is copied as it goes.
        val delegate = super.getWriter()
        val tee =
            object : Writer() {
                override fun write(
                    cbuf: CharArray,
                    off: Int,
                    len: Int,
                ) {
                    delegate.write(cbuf, off, len)
                    guarded(Unit) {
                        val bytes = String(cbuf, off, len).toByteArray(charset(characterEncoding ?: Charsets.ISO_8859_1.name()))
                        copy(bytes, 0, bytes.size)
                    }
                }

                override fun flush() = delegate.flush()

                override fun close() = delegate.close()
            }
        return PrintWriter(tee).also { writer = it }
    }

    override fun sendError(
        sc: Int,
        msg: String?,
    ) {
        super.sendError(sc, msg)
        errorSent = true
    }

    override fun sendError(sc: Int) {
        super.sendError(sc)
        errorSent = true
    }

    override fun resetBuffer() {
        super.resetBuffer()
        synchronized(head) {
            head.reset()
            overflowed = false
        }
    }

    override fun reset() {
        super.reset()
        synchronized(head) {
            head.reset()
            overflowed = false
        }
    }
}
