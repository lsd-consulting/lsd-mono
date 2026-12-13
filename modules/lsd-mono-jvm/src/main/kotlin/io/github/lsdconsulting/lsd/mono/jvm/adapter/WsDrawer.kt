@file:OptIn(InternalLsdApi::class)

package io.github.lsdconsulting.lsd.mono.jvm.adapter

import io.github.lsdconsulting.lsd.mono.jvm.Interaction
import io.github.lsdconsulting.lsd.mono.jvm.InteractionKind
import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import io.github.lsdconsulting.lsd.mono.jvm.JsonText
import io.github.lsdconsulting.lsd.mono.jvm.LsdScenario
import java.time.Instant

/**
 * What one WebSocket draws, either end of it: each message as an arrow (the first [shown]; the
 * rest are counted in a note on [noteOn] when it closes), the close from whichever side closed
 * first, and any error. Nothing is drawn after the close, nor once [isLive] says the scenario has
 * finished. The adapter supplies only how its frames are described and how its close is labelled
 * ([closeLabel]); every step runs through [guard], so capture never breaks the socket.
 */
@InternalLsdApi
public class WsDrawer(
    public val scenario: LsdScenario,
    private val noteOn: String,
    private val shown: Int,
    private val guard: CaptureGuard,
    private val isLive: () -> Boolean = { true },
) {
    /** Guards [drawn], [skipped], [closed] and the drawing itself, so nothing is drawn after the close. */
    private val lock = Any()
    private var drawn = 0
    private var skipped = 0
    private var closed = false

    public val isClosed: Boolean get() = synchronized(lock) { closed }

    /**
     * Draws a message and returns its span id, or null when it is left out (over the cap, closed,
     * or no longer live). [describe] gives its label and what the popup shows, and is called only
     * for a message that is drawn. The check and the drawing are one step under [lock], so a
     * message is never drawn after the close arrow.
     */
    public fun message(
        from: String,
        to: String,
        status: String? = null,
        describe: () -> Pair<String, Any?>,
    ): String? =
        guard.guarded(null) {
            synchronized(lock) {
                if (closed || !isLive()) return@guarded null
                if (drawn >= shown) {
                    // Stops at the cap, so a very long-lived socket never wraps the count.
                    if (skipped < Int.MAX_VALUE) skipped++
                    return@guarded null
                }
                drawn++
                val id = CallIds.newId()
                val (label, data) = describe()
                scenario.ingest(
                    Interaction
                        .builder(InteractionKind.MESSAGE, from, to, label)
                        .status(status)
                        .interactionId(id)
                        .source(CallIds.SOURCE)
                        .startedAt(Instant.now())
                        .data(data)
                        .build(),
                )
                id
            }
        }

    /** Draws a message already described (a STOMP frame), under the same cap. */
    public fun arrow(
        from: String,
        to: String,
        label: String,
        data: Any?,
        status: String? = null,
    ): String? = message(from, to, status) { label to data }

    /** Draws the close, once, labelled [label] (see [closeLabel]), after a note of the messages left out: false when it was already closed. */
    public fun close(
        from: String,
        to: String,
        label: String,
    ): Boolean =
        guard.guarded(false) {
            synchronized(lock) {
                if (closed) return@guarded false
                closed = true
                if (!isLive()) return@guarded true
                if (skipped > 0) scenario.note("… $skipped more WebSocket message${if (skipped == 1) "" else "s"} not drawn", on = noteOn)
                scenario.ingest(
                    Interaction
                        .builder(InteractionKind.MESSAGE, from, to, label)
                        .source(CallIds.SOURCE)
                        .startedAt(Instant.now())
                        .build(),
                )
                true
            }
        }

    /** Draws [e] as an error arrow, unless the socket has closed. */
    public fun error(
        from: String,
        to: String,
        e: Throwable,
    ): Unit =
        guard.guarded(Unit) {
            synchronized(lock) {
                if (closed || !isLive()) return@guarded
                scenario.ingest(
                    Interaction
                        .builder(InteractionKind.MESSAGE, from, to, e.javaClass.simpleName)
                        .status("error")
                        .source(CallIds.SOURCE)
                        .startedAt(Instant.now())
                        .data(e.toString())
                        .build(),
                )
            }
        }

    @InternalLsdApi
    public companion object {
        /** The label of a text message whose class is not known. */
        public const val TEXT_LABEL: String = "text message"

        /** How many messages each WebSocket draws by default before it only counts them. */
        public const val DEFAULT_MESSAGES_SHOWN: Int = 20

        /** `binary (3 bytes)`. */
        public fun binaryLabel(size: Int): String = "binary ($size bytes)"

        /**
         * `close 1000 bye`, or `close` for a close with no code. [reason] is what the framework
         * says about the close (its reason text, or the name of a known code); blank is left out.
         */
        public fun closeLabel(
            code: Int?,
            reason: String?,
        ): String {
            if (code == null) return "close"
            val why = reason?.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""
            return "close $code$why"
        }

        /** The popup's note for a text message of [size] bytes, over the body limit. */
        public fun tooLarge(size: Int): Map<String, Any> = mapOf("notShown" to "larger than ${BodyCapture.LIMIT / 1024} KiB", "size" to size)

        /**
         * What the popup shows of a text message: a note when it is over the body limit, else
         * [read] of its bytes (by default nothing for none, JSON as a tree, else the text).
         */
        public fun text(
            bytes: ByteArray,
            read: (ByteArray) -> Any? = ::readText,
        ): Any? = if (bytes.size > BodyCapture.LIMIT) tooLarge(bytes.size) else read(bytes)

        private fun readText(bytes: ByteArray): Any? = bytes.takeIf { it.isNotEmpty() }?.let { JsonText.parse(it) ?: it }
    }
}
