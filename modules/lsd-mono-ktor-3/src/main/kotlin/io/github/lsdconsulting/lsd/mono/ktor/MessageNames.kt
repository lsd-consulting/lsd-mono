package io.github.lsdconsulting.lsd.mono.ktor

import io.github.lsdconsulting.lsd.mono.jvm.adapter.PayloadNameCache
import io.github.lsdconsulting.lsd.mono.ktor.Calls.guarded
import io.ktor.websocket.Frame

/**
 * The class each WebSocket frame was written from, when a converter wrapped by
 * [LsdKtor.labelled] wrote it, so the arrow is labelled `PriceChanged` rather than
 * `text message`. A frame is keyed by its type and bytes (see [PayloadNameCache]).
 */
internal object MessageNames {
    private val cache = PayloadNameCache()

    /** Remembers [value]'s class for [frame]: a class of the app's own, not a JDK or Kotlin one. */
    fun record(
        frame: Frame,
        value: Any?,
    ) = guarded(Unit) { cache.record(frame.frameType.name, frame.data, value) }

    fun of(frame: Frame): String? = guarded(null) { cache.of(frame.frameType.name, frame.data) }
}
