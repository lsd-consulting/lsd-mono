package io.github.lsdconsulting.lsd.mono.http4k

import io.github.lsdconsulting.lsd.mono.http4k.Calls.guarded
import io.github.lsdconsulting.lsd.mono.jvm.adapter.PayloadNameCache
import org.http4k.core.MemoryBody
import org.http4k.websocket.WsMessage

/**
 * The class each WebSocket message was written from, when [LsdHttp4k.labelled]'s lens wrote it,
 * so the arrow is labelled `PriceChanged` rather than `text message`. A message in memory is keyed
 * by its mode and bytes (see [PayloadNameCache]); a streamed one is never named.
 */
internal object MessageNames {
    private val cache = PayloadNameCache()

    /** Remembers [value]'s class for [message]: a class of the app's own, not a JDK or Kotlin one. */
    fun record(
        message: WsMessage,
        value: Any?,
    ) = guarded(Unit) {
        val body = message.body as? MemoryBody ?: return@guarded
        cache.record(message.mode.name, body.payload, value)
    }

    fun of(message: WsMessage): String? =
        guarded(null) {
            val body = message.body as? MemoryBody ?: return@guarded null
            cache.of(message.mode.name, body.payload)
        }
}
