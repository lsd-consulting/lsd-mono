package io.github.lsdconsulting.lsd.mono.springboot

import io.github.lsdconsulting.lsd.mono.jvm.LsdScenario
import io.github.lsdconsulting.lsd.mono.jvm.adapter.PayloadNameCache
import io.github.lsdconsulting.lsd.mono.jvm.adapter.WsDrawer
import org.springframework.core.env.Environment
import org.springframework.web.socket.BinaryMessage
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketMessage

/** What one WebSocket draws (see [WsDrawer]): nothing once its scenario has finished. */
internal fun wsDrawing(
    scenario: LsdScenario,
    noteOn: String,
    shown: Int,
): WsDrawer = WsDrawer(scenario, noteOn, shown, SpringScenarios.guard) { SpringScenarios.isRunning(scenario) }

/** Draws [message] and returns its span id, or null when it is left out (a ping or pong, over the cap, or closed). */
internal fun WsDrawer.message(
    from: String,
    to: String,
    message: WebSocketMessage<*>,
): String? = if (SpringWs.isDrawn(message)) message(from, to) { SpringWs.describe(message) } else null

/** Draws the close, once: false when it was already drawn. */
internal fun WsDrawer.close(
    from: String,
    to: String,
    status: CloseStatus,
): Boolean = close(from, to, WsDrawer.closeLabel(status.code, status.reason))

internal object SpringWs {
    const val SHOWN_PROPERTY: String = "lsd.mono.spring.websocket.messages-shown"

    /** How many of a socket's messages are drawn: `lsd.mono.spring.websocket.messages-shown`, 20 by default. */
    fun shown(env: Environment): Int {
        val shown = env.getProperty(SHOWN_PROPERTY, Int::class.java, WsDrawer.DEFAULT_MESSAGES_SHOWN)
        require(shown >= 0) { "$SHOWN_PROPERTY must not be negative: $shown" }
        return shown
    }

    /** Text and binary messages are drawn; pings and pongs are not. */
    fun isDrawn(message: WebSocketMessage<*>): Boolean = message is TextMessage || message is BinaryMessage

    /**
     * A message's label and what the popup shows. The label is short, `text message` or
     * `binary (3 bytes)`: the app writes a raw message itself, so its class is not known (STOMP
     * frames are labelled with theirs, see [LsdStompOutbound]). A text message is shown whole in
     * the popup (folded if it is JSON), unless it is over the body limit.
     */
    fun describe(message: WebSocketMessage<*>): Pair<String, Any?> =
        when (message) {
            is TextMessage -> WsDrawer.TEXT_LABEL to popup(message.asBytes())
            else -> WsDrawer.binaryLabel(message.payloadLength) to null
        }

    /** What the popup shows of a text payload: JSON as a tree, else the text; a note when it is too large. */
    fun popup(bytes: ByteArray): Any? = WsDrawer.text(bytes) { Bodies.read(it, "application/json") }
}

/** The labels STOMP frames carry: the simple name of the class a payload was written from or read into. */
internal object MessageNames {
    /** The header [NamingMessageConverter] puts on each message it writes, naming the payload's class. */
    const val HEADER: String = "lsdPayloadType"

    /** `PriceChanged`; none for an anonymous class, an array, or a String, List or Map. */
    fun nameOf(type: Class<*>): String? = PayloadNameCache.nameOf(type)
}
