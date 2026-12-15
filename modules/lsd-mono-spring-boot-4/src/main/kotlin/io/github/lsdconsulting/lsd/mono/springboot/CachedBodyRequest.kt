package io.github.lsdconsulting.lsd.mono.springboot

import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStreamReader

/** The request with its (small) body read up front, so both the diagram and the app can read it. */
internal class CachedBodyRequest private constructor(
    request: HttpServletRequest,
    val body: ByteArray,
) : HttpServletRequestWrapper(request) {
    override fun getInputStream(): ServletInputStream {
        val input = ByteArrayInputStream(body)
        return object : ServletInputStream() {
            override fun read(): Int = input.read()

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int = input.read(b, off, len)

            override fun isFinished(): Boolean = input.available() == 0

            override fun isReady(): Boolean = true

            override fun setReadListener(listener: ReadListener) {
                listener.onDataAvailable()
                listener.onAllDataRead()
            }
        }
    }

    override fun getReader(): BufferedReader =
        BufferedReader(InputStreamReader(inputStream, characterEncoding ?: Charsets.UTF_8.name()))

    companion object {
        fun of(request: HttpServletRequest): HttpServletRequest {
            val length = request.contentLengthLong
            if (length <= 0 || length > Bodies.LIMIT || request.contentType?.startsWith("multipart/") == true) return request
            return CachedBodyRequest(request, request.inputStream.readAllBytes())
        }
    }
}
