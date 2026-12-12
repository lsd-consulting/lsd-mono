package io.github.lsdconsulting.lsd.mono.http4k

import io.github.lsdconsulting.lsd.mono.jvm.LsdScenario
import io.github.lsdconsulting.lsd.mono.jvm.adapter.BodyCapture
import io.github.lsdconsulting.lsd.mono.jvm.adapter.WsDrawer
import org.http4k.core.MemoryBody
import org.http4k.websocket.WsMessage
import org.http4k.websocket.WsStatus

/** What one WebSocket draws (see [WsDrawer]), with http4k's messages and statuses. */
internal fun wsDrawing(
    scenario: LsdScenario,
    noteOn: String,
    shown: Int,
): WsDrawer = WsDrawer(scenario, noteOn, shown, Calls.guard)

/** Draws [message] and returns its span id, or null when it is left out (over the cap, or closed). */
internal fun WsDrawer.message(
    from: String,
    to: String,
    message: WsMessage,
): String? = message(from, to) { WsMessages.describe(message) }

/** Draws the close, once: `close 1000 Normal`, with http4k's description of the status. */
internal fun WsDrawer.close(
    from: String,
    to: String,
    status: WsStatus,
): Boolean = close(from, to, WsDrawer.closeLabel(status.code, status.description))

internal object WsMessages {
    /**
     * A message's label and what the popup shows. The label is short: the class it was
     * written from when [LsdHttp4k.labelled] wrote it, else `text message` or
     * `binary (3 bytes)`. A text message is shown whole in the popup (folded if it is JSON),
     * unless it is over the body limit.
     */
    fun describe(message: WsMessage): Pair<String, Any?> {
        val body = message.body
        if (body !is MemoryBody) return "binary stream" to null
        val view = body.payload.duplicate()
        val size = view.remaining()
        val name = MessageNames.of(message)
        if (message.mode == WsMessage.Mode.Binary) return (name ?: WsDrawer.binaryLabel(size)) to null
        val label = name ?: WsDrawer.TEXT_LABEL
        // Too large to show, as for an HTTP body: not copied out of the buffer.
        if (size > BodyCapture.LIMIT) return label to WsDrawer.tooLarge(size)
        return label to WsDrawer.text(ByteArray(size).also { view.get(it) })
    }
}
