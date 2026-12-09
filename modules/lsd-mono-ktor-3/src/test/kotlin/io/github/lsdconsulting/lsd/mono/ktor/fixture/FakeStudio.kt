package io.github.lsdconsulting.lsd.mono.ktor.fixture

import io.github.lsdconsulting.lsd.mono.report.model.testing.Json
import io.github.lsdconsulting.lsd.mono.report.model.testing.JsonObject
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList

/**
 * LSD Studio's live endpoint as far as app mode needs it: welcomes a hello, and answers
 * report.done with stored, closing 1000. Records every text frame it is sent.
 */
class FakeStudio : AutoCloseable {
    /** Every text frame received, in order. */
    val frames: MutableList<String> = CopyOnWriteArrayList()

    private val server: EmbeddedServer<*, *> =
        embeddedServer(CIO, port = 0) {
            install(WebSockets)
            routing {
                webSocket("/ws/captures") {
                    for (frame in incoming) {
                        if (frame !is Frame.Text) continue
                        val text = frame.readText()
                        frames.add(text)
                        when ((Json.parse(text) as JsonObject).string("type")) {
                            "hello" -> send(Frame.Text(WELCOME))
                            "report.done" -> {
                                send(Frame.Text("""{"type":"stored","reportId":"r1"}"""))
                                close(CloseReason(CloseReason.Codes.NORMAL, "stored"))
                            }
                        }
                    }
                }
            }
        }.start(wait = false)

    val url: String = "ws://127.0.0.1:${runBlocking {
        server.engine
            .resolvedConnectors()
            .first()
            .port
    }}/ws/captures"

    /** The frames' types, in order. */
    fun types(): List<String?> = frames.map { (Json.parse(it) as JsonObject).string("type") }

    /** The frames of [type], parsed. */
    fun of(type: String): List<JsonObject> = frames.map { Json.parse(it) as JsonObject }.filter { it.string("type") == type }

    override fun close() = server.stop(0, 0)

    private companion object {
        const val WELCOME = """{"type":"welcome","protocol":"lsd-live","version":"0.1.0","reportId":"r1","url":"/reports/r1"}"""
    }
}
