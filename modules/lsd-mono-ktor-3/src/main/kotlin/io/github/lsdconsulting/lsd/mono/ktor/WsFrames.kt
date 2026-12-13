package io.github.lsdconsulting.lsd.mono.ktor

import io.github.lsdconsulting.lsd.mono.jvm.LsdScenario
import io.github.lsdconsulting.lsd.mono.jvm.adapter.WsDrawer
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame

/** What one WebSocket draws (see [WsDrawer]), with Ktor's frames and close reasons. */
internal fun wsDrawing(
    scenario: LsdScenario,
    noteOn: String,
    shown: Int,
): WsDrawer = WsDrawer(scenario, noteOn, shown, Calls.guard)

/** Draws [frame] and returns its span id, or null when it is left out (over the cap, or closed). */
internal fun WsDrawer.message(
    from: String,
    to: String,
    frame: Frame,
    unread: String? = null,
): String? = message(from, to) { WsFrames.describe(frame, unread) }

/** Draws the close, once, after a note of the messages left out. */
internal fun WsDrawer.close(
    from: String,
    to: String,
    reason: CloseReason?,
): Boolean = close(from, to, WsFrames.closeLabel(reason))

internal object WsFrames {
    /**
     * `close 1000 bye`, `close 1001 GOING_AWAY` (the known code's name when there is no
     * reason text), or `close` for a close frame with no code.
     */
    fun closeLabel(reason: CloseReason?): String =
        WsDrawer.closeLabel(reason?.code?.toInt(), reason?.let { it.message.takeIf { m -> m.isNotBlank() } ?: it.knownReason?.name })

    /**
     * A frame's label and what the popup shows. The label is short: the class it was written
     * from when a converter wrapped by [LsdKtor.labelled] wrote it, else `text message` or
     * `binary (3 bytes)`. A text frame is shown whole in the popup (folded if it is JSON),
     * unless it is over the body limit or [unread] says why its bytes mean nothing as they are
     * (compressed, or one fragment of a message).
     */
    fun describe(
        frame: Frame,
        unread: String? = null,
    ): Pair<String, Any?> {
        val bytes = frame.data
        val name = if (unread == null) MessageNames.of(frame) else null
        if (frame is Frame.Binary) return (name ?: WsDrawer.binaryLabel(bytes.size)) to null
        val label = name ?: WsDrawer.TEXT_LABEL
        if (unread != null) return label to mapOf("notShown" to unread, "size" to bytes.size)
        return label to WsDrawer.text(bytes)
    }
}
