package io.github.lsdconsulting.lsd.mono.springboot

import io.github.lsdconsulting.lsd.mono.jvm.LsdHeaders
import io.github.lsdconsulting.lsd.mono.jvm.LsdScenario
import io.github.lsdconsulting.lsd.mono.springboot.SpringScenarios.guarded
import org.reactivestreams.Publisher
import org.springframework.core.env.Environment
import org.springframework.core.io.buffer.DataBuffer
import org.springframework.http.server.reactive.HttpHandler
import org.springframework.http.server.reactive.ServerHttpResponse
import org.springframework.http.server.reactive.ServerHttpResponseDecorator
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.util.concurrent.atomic.AtomicReference

/**
 * Wraps the server's response, ahead of every WebFlux filter and exception handler, for a request
 * made during a test, so the reply a failed handler gets from the app's error handling (Spring
 * Boot's error attributes, a `ProblemDetail`, a `@ControllerAdvice`) can be drawn as it is
 * written. [LsdWebFilter] arms it when the handler fails; until then, and for any request outside
 * a test, it only passes things through.
 */
internal class ErrorCapturingResponse(
    delegate: ServerHttpResponse,
) : ServerHttpResponseDecorator(delegate) {
    private val armed = AtomicReference<((Int, Any?, Map<String, String>) -> Unit)?>()
    private val tap = BodyTap()

    /** Draw the reply, with [draw], once the error is written. */
    fun arm(draw: (Int, Any?, Map<String, String>) -> Unit) = armed.set(draw)

    /** Draws the armed reply with its status and what was written of its body; once. */
    fun fire() {
        val draw = armed.getAndSet(null) ?: return
        guarded(Unit) { draw(statusCode?.value() ?: 500, tap.read(headers.contentType?.toString()), flatten(headers)) }
    }

    override fun writeWith(body: Publisher<out DataBuffer>): Mono<Void> {
        if (armed.get() == null) return super.writeWith(body)
        return super.writeWith(Flux.from(body).doOnNext(tap::copy).doOnComplete(::fire)).doFinally { fire() }
    }

    override fun writeAndFlushWith(body: Publisher<out Publisher<out DataBuffer>>): Mono<Void> {
        if (armed.get() == null) return super.writeAndFlushWith(body)
        return super.writeAndFlushWith(Flux.from(body).map { chunk -> Flux.from(chunk).doOnNext(tap::copy) }).doFinally { fire() }
    }

    override fun setComplete(): Mono<Void> {
        fire()
        return super.setComplete()
    }

    companion object {
        /** Whether a reactive app reads a multipart request's parts: unless `lsd.mono.spring.multipart.parts.enabled=false`. */
        fun readsParts(env: Environment): Boolean = env.getProperty("lsd.mono.spring.multipart.parts.enabled", Boolean::class.java, true)

        /** Ours, under whatever decorators came after it; null when the response was not wrapped. */
        fun of(response: ServerHttpResponse): ErrorCapturingResponse? {
            var current: ServerHttpResponse? = response
            while (current != null) {
                if (current is ErrorCapturingResponse) return current
                current = (current as? ServerHttpResponseDecorator)?.delegate
            }
            return null
        }

        /**
         * The server's handler (or a `WebTestClient`'s, bound to the context), wrapping the
         * response of each request made during a test and, with [readParts], reading the parts of
         * a multipart request before the app does (see [InboundParts]).
         */
        fun decorate(
            handler: HttpHandler,
            readParts: Boolean = true,
        ): HttpHandler = decorate(handler) { readParts }

        /** As above, deciding per scenario whether to read a multipart request's parts. */
        fun decorate(
            handler: HttpHandler,
            readParts: (LsdScenario) -> Boolean,
        ): HttpHandler =
            HttpHandler { request, response ->
                val scenario = guarded(null) { SpringScenarios.resolve(request.headers.getFirst(LsdHeaders.SCENARIO)) }
                // Always wrapped, even with no scenario yet: an app mode request begins its scenario later, in
                // the web filter, and still needs to know what the app's error handling wrote. Until the filter
                // arms it, the wrapper only passes everything through.
                val capture = ErrorCapturingResponse(response)
                val handled =
                    if (scenario != null && InboundParts.isMultipart(request) && readParts(scenario)) {
                        InboundParts.read(request) { handler.handle(it, capture) }
                    } else {
                        handler.handle(request, capture)
                    }
                // Whatever the app's error handling did or did not write, the reply is drawn by the end.
                handled.doFinally { capture.fire() }
            }
    }
}
