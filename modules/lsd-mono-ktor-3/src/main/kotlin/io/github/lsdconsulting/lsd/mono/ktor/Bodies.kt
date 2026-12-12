package io.github.lsdconsulting.lsd.mono.ktor

import io.github.lsdconsulting.lsd.mono.jvm.adapter.BodyCapture
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import kotlin.coroutines.cancellation.CancellationException

/**
 * How Ktor hands bodies over, for the inspector (see [BodyCapture] for what is shown):
 *
 * - A stream of known length up to [BodyCapture.LIMIT] is read (it is no more than it says), and
 *   the app is handed the same bytes.
 * - A response stream of unknown length is passed on at once and copied as it goes, up to the
 *   limit: the reply is shown when it ends or is closed, so a stream that only ends once the
 *   caller reads it is never held up. One closed before its end is shown with a note of how far
 *   it got.
 * - A request stream of unknown length is passed on unread and shown as a note, because the
 *   request is drawn before the app reads it.
 */
internal object Bodies {
    /**
     * The first [max] bytes [source] has (all of it, for a body no longer than it said), or the
     * failure that stopped it.
     */
    suspend fun readHead(
        source: ByteReadChannel,
        max: Int,
    ): Result<ByteArray> {
        val head = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        return try {
            while (head.size() < max) {
                val n = source.readAvailable(chunk, 0, minOf(chunk.size, max - head.size()))
                if (n < 0) break
                head.write(chunk, 0, n)
            }
            source.closedCause?.let { Result.failure(it) } ?: Result.success(head.toByteArray())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /**
     * The reply as the app hands it on, now, or null to keep [content]; [shown] gets its body as
     * drawn, now or (for a stream) once it has been written to its end or closed. [shown] is
     * called at most once, and exactly once unless the stream is never written.
     */
    fun respond(
        content: OutgoingContent,
        encoding: String?,
        shown: (Any?, Boolean) -> Unit,
    ): OutgoingContent? {
        val once = BodyCapture.Once(Calls.guard, shown)
        return try {
            replace(content, encoding, once)
        } catch (e: VirtualMachineError) {
            throw e
        } catch (e: Throwable) {
            Calls.guard.warnOnce(e)
            once(null)
            null
        }
    }

    private fun replace(
        content: OutgoingContent,
        encoding: String?,
        once: BodyCapture.Once,
    ): OutgoingContent? {
        val contentType = content.contentType?.toString()
        when (content) {
            is OutgoingContent.ByteArrayContent -> {
                val bytes = content.bytes()
                once(if (bytes.size > BodyCapture.LIMIT) BodyCapture.tooLarge(bytes.size.toLong()) else BodyCapture.show(bytes, encoding, contentType))
                return null
            }
            is OutgoingContent.ContentWrapper -> return replace(content.delegate(), encoding, once)?.let { content.copy(it) }
            is OutgoingContent.ReadChannelContent, is OutgoingContent.WriteChannelContent -> {
                val summary = BodyCapture.summary(contentType, encoding, content.contentLength)
                if (summary == null) return TeeContent(content, BodyCapture.Keeper(contentType, Calls.guard, once))
                once(summary.value)
                return null
            }
            else -> {
                once(null)
                return null
            }
        }
    }

    fun encoding(headers: Headers): String? = BodyCapture.encoding(headers[HttpHeaders.ContentEncoding])

    /** [original], written as it would be, with what passes kept for the diagram. */
    private class TeeContent(
        private val original: OutgoingContent,
        private val keeper: BodyCapture.Keeper,
    ) : OutgoingContent.WriteChannelContent() {
        override val contentType: ContentType? get() = original.contentType
        override val contentLength: Long? get() = original.contentLength
        override val status: HttpStatusCode? get() = original.status
        override val headers: Headers get() = original.headers

        override fun <T : Any> getProperty(key: AttributeKey<T>): T? = original.getProperty(key)

        override fun <T : Any> setProperty(
            key: AttributeKey<T>,
            value: T?,
        ) = original.setProperty(key, value)

        override fun trailers(): Headers? = original.trailers()

        override suspend fun writeTo(channel: ByteWriteChannel) {
            when (original) {
                is ReadChannelContent -> keeper.copy(original.readFrom(), channel)
                else ->
                    coroutineScope {
                        val pipe = io.ktor.utils.io
                            .ByteChannel()
                        launch {
                            try {
                                (original as WriteChannelContent).writeTo(pipe)
                                pipe.flushAndClose()
                            } catch (e: Throwable) {
                                pipe.cancel(e)
                            }
                        }
                        keeper.copy(pipe, channel)
                    }
            }
        }
    }
}

/** Copies [source] to [sink] as it comes, flushing each chunk so nothing is held back, and keeps what passes. */
internal suspend fun BodyCapture.Keeper.copy(
    source: ByteReadChannel,
    sink: ByteWriteChannel,
) {
    val chunk = ByteArray(8192)
    try {
        while (true) {
            val n = source.readAvailable(chunk)
            if (n < 0) break
            keep(chunk, 0, n)
            sink.writeFully(chunk, 0, n)
            sink.flush()
        }
        source.closedCause?.let { throw it }
    } catch (e: Throwable) {
        source.cancel(e)
        finish(closedEarly = true)
        throw e
    }
    finish(closedEarly = false)
}
