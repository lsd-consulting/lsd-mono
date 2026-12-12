@file:OptIn(InternalLsdApi::class)

package io.github.lsdconsulting.lsd.mono.jvm.adapter

import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import io.github.lsdconsulting.lsd.mono.jvm.JsonText
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * HTTP bodies as the inspector shows them, shared by the adapters, which keep only how their
 * framework hands a body over (a channel, a stream, a buffer).
 *
 * - A body in memory, or a stream of known length up to [LIMIT], is shown as it is: JSON as a
 *   structure the inspector can fold ([show]), anything else as text (or bytes).
 * - An event stream, a body known to be larger than [LIMIT] and a compressed body are summarised
 *   rather than read ([summary]).
 * - A stream of unknown length is copied as it passes, up to [LIMIT], by a [Keeper], and shown
 *   once when it ends or is closed ([Once]).
 */
@InternalLsdApi
public object BodyCapture {
    /** Bodies larger than this are not buffered or shown. */
    public const val LIMIT: Int = 256 * 1024

    /** What is shown without reading a body. */
    @InternalLsdApi
    public class Summary(
        public val value: Any?,
    )

    /** What is shown without reading a body of [length] bytes (null when unknown), or null when it has to be read. */
    public fun summary(
        contentType: String?,
        encoding: String?,
        length: Long?,
    ): Summary? =
        when {
            isEventStream(contentType) -> Summary(mapOf("stream" to contentType))
            length == 0L -> Summary(null)
            length != null && length > LIMIT -> Summary(tooLarge(length))
            // A gzip (or other) encoded body is bytes nobody can read on the diagram: never read it.
            encoding != null ->
                Summary(
                    buildMap {
                        put("encoding", encoding)
                        length?.let { put("size", it) }
                    },
                )
            else -> null
        }

    /** A `Content-Encoding` that changes the bytes: none for a blank one or `identity`. */
    public fun encoding(value: String?): String? = value?.takeUnless { it.isBlank() || it.equals("identity", ignoreCase = true) }

    /** The note for a request stream of unknown length, which is passed on unread. */
    public fun unknownLength(contentType: String?): Map<String, Any> =
        buildMap {
            put("notShown", "a stream of unknown length, passed on unread")
            contentType?.let { put("contentType", it) }
        }

    /** [bytes] as drawn: nothing for none, a note for an encoded body, JSON as a structure, else the bytes. */
    public fun show(
        bytes: ByteArray,
        encoding: String?,
        contentType: String?,
    ): Any? =
        when {
            bytes.isEmpty() -> null
            encoding != null -> mapOf("encoding" to encoding, "size" to bytes.size)
            // JSON as a structure the inspector can fold; anything else as text (or bytes).
            JsonText.isJson(contentType) -> JsonText.parse(bytes) ?: bytes
            else -> bytes
        }

    /** The note for a body larger than [LIMIT], with its [size] when known. */
    public fun tooLarge(size: Long?): Map<String, Any> =
        buildMap {
            put("notShown", "larger than ${LIMIT / 1024} KiB")
            size?.let { put("size", it) }
        }

    public fun isEventStream(contentType: String?): Boolean = contentType?.contains("text/event-stream", ignoreCase = true) == true

    /**
     * Calls [shown] the first time only, with the body as drawn and whether a stream was closed
     * before its end, through [guard] so a failing callback never reaches the app. Used as a plain
     * `(Any?) -> Unit` where that does not matter.
     */
    @InternalLsdApi
    public class Once(
        private val guard: CaptureGuard,
        private val shown: (Any?, Boolean) -> Unit,
    ) : (Any?) -> Unit {
        public constructor(guard: CaptureGuard, shown: (Any?) -> Unit) : this(guard, { data, _ -> shown(data) })

        private val done = AtomicBoolean()

        override fun invoke(data: Any?): Unit = invoke(data, false)

        public operator fun invoke(
            data: Any?,
            closedEarly: Boolean,
        ) {
            if (done.compareAndSet(false, true)) guard.guarded(Unit) { shown(data, closedEarly) }
        }
    }

    /**
     * Keeps the first [LIMIT] bytes of a stream as they pass ([keep]) and shows them through
     * [shown] when the stream ends or is closed ([finish]). [keep] and [finish] are safe from different
     * threads (a reader and a closer), as long as only one thread calls [keep].
     */
    @InternalLsdApi
    public class Keeper(
        private val contentType: String?,
        private val guard: CaptureGuard,
        private val shown: Once,
    ) {
        private val kept = ByteArrayOutputStream()
        private var passed = 0L

        /** How many bytes have passed. */
        public val total: Long get() = synchronized(this) { passed }

        public fun keep(
            bytes: ByteArray,
            off: Int,
            n: Int,
        ): Unit = synchronized(this) {
            passed += n
            val room = LIMIT - kept.size()
            if (room > 0) kept.write(bytes, off, minOf(room, n))
        }

        /**
         * Shows what was kept, once. A stream closed before its end is marked as such, with what
         * passed if it came to no more than [LIMIT], so a partial body is never taken for the whole one.
         */
        public fun finish(closedEarly: Boolean): Unit = synchronized(this) {
            shown(
                guard.guarded(null) {
                    when {
                        closedEarly -> closedAt()
                        total > LIMIT -> tooLarge(total)
                        else -> show(kept.toByteArray(), null, contentType)
                    }
                },
                closedEarly,
            )
        }

        private fun closedAt(): Map<String, Any> =
            buildMap {
                put("note", "closed after $total bytes, not read to the end")
                if (total <= LIMIT) show(kept.toByteArray(), null, contentType)?.let { put("body", it) }
            }
    }
}
