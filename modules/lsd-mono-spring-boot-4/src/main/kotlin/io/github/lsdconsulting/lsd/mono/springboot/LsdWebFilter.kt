package io.github.lsdconsulting.lsd.mono.springboot

import io.github.lsdconsulting.lsd.mono.jvm.Interaction
import io.github.lsdconsulting.lsd.mono.jvm.InteractionKind
import io.github.lsdconsulting.lsd.mono.jvm.LsdHeaders
import io.github.lsdconsulting.lsd.mono.jvm.LsdScenario
import io.github.lsdconsulting.lsd.mono.jvm.adapter.BodyCapture
import io.github.lsdconsulting.lsd.mono.jvm.adapter.CallIds
import io.github.lsdconsulting.lsd.mono.jvm.domain.Trace
import io.github.lsdconsulting.lsd.mono.springboot.SpringScenarios.guarded
import org.reactivestreams.Publisher
import org.springframework.core.Ordered
import org.springframework.core.io.buffer.DataBuffer
import org.springframework.core.io.buffer.DataBufferUtils
import org.springframework.http.HttpHeaders
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.http.server.reactive.ServerHttpRequestDecorator
import org.springframework.http.server.reactive.ServerHttpResponse
import org.springframework.http.server.reactive.ServerHttpResponseDecorator
import org.springframework.web.ErrorResponse
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.CoreSubscriber
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The WebFlux twin of [LsdInboundFilter]: draws every request a reactive app serves during a test,
 * annotated controllers and router functions alike, `Client → Shop: POST /orders`, and the reply
 * with its status, body and latency. The request it is serving goes into Reactor's context (see
 * [LsdReactor]) so its outbound `WebClient` calls nest under it on whatever thread they run.
 * Outside a test (no scenario running) it passes straight through.
 *
 * Nothing is drawn or entered until the server subscribes: a filter chain that is assembled but
 * never run leaves no request behind, and the request is served from subscription to its end.
 */
internal class LsdWebFilter(
    private val namesFor: (LsdScenario) -> ParticipantNames,
) : WebFilter,
    Ordered {
    /** The app's names, from its own environment. */
    constructor(names: ParticipantNames) : this({ names })

    override fun getOrder(): Int = Ordered.HIGHEST_PRECEDENCE + 10

    override fun filter(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
    ): Mono<Void> {
        val request = exchange.request
        val scenario =
            guarded(null) { SpringScenarios.resolve(request.headers.getFirst(LsdHeaders.SCENARIO)) }
                // Nothing owns this request: in app mode it is a scenario of its own (see AppRequest), begun on subscription.
                ?: return Mono.defer {
                    val app = guarded(null) { AppRequest.begin(request.method.name(), request.path.value()) }
                    if (app == null) chain.filter(exchange) else open(exchange, chain, app.scenario, app)
                }
        return open(exchange, chain, scenario, null)
    }

    /** Reads a small body up front if there is one, then serves the request. */
    private fun open(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
        scenario: LsdScenario,
        app: AppRequest?,
    ): Mono<Void> {
        val request = exchange.request
        // A small body of known length is read up front and handed to the app again, as the servlet filter does.
        val cache =
            guarded(false) {
                request.headers.contentLength in 1..Bodies.LIMIT.toLong() && request.headers.contentType?.type != "multipart"
            }
        if (!cache) return Mono.defer { serve(exchange, chain, scenario, null, app) }
        return DataBufferUtils
            .join(request.body)
            .map { joined ->
                try {
                    ByteArray(joined.readableByteCount()).also { joined.read(it) }
                } finally {
                    DataBufferUtils.release(joined)
                }
            }
            // The request was never served if its body could not be read: the scenario ends here.
            .doOnError { app?.end(it, null) }
            .doOnCancel { app?.end(null, null, cancelled = true) }
            .defaultIfEmpty(ByteArray(0))
            .flatMap { serve(exchange, chain, scenario, it, app) }
    }

    /** Called once the server subscribes (from [Mono.defer] or once the body is read), never before. */
    private fun serve(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
        scenario: LsdScenario,
        body: ByteArray?,
        app: AppRequest?,
    ): Mono<Void> {
        val request = exchange.request
        val names = namesFor(scenario)
        val id = CallIds.newId()
        val caller = request.headers.getFirst(SpringScenarios.CALLER_HEADER)?.takeIf { it.isNotBlank() } ?: names.client
        val t0 = System.nanoTime()
        ingestRequest(scenario, request, names, caller, id, body)
        val response = TappedResponse(exchange.response)
        val served =
            guarded(exchange) {
                exchange
                    .mutate()
                    .request(if (body == null) request else ReplayedRequest(request, body))
                    .response(response)
                    .build()
            }
        val done = AtomicBoolean()
        SpringScenarios.enter(scenario, id)
        val work = SpringScenarios.Current(scenario, id)
        // A chain that throws instead of returning a Mono still gets its reply and leaves the request.
        val handled =
            SpringScenarios.within(work) {
                try {
                    chain.filter(served)
                } catch (e: Exception) {
                    Mono.error(e)
                }
            }
        return ServedOnThisThread(
            handled
                .contextWrite { LsdReactor.write(it, work) }
                .doOnSuccess { finish(null, false, done, scenario, names, caller, id, t0, response, exchange, app) }
                .doOnError { finish(it, false, done, scenario, names, caller, id, t0, response, exchange, app) }
                .doOnCancel { finish(null, true, done, scenario, names, caller, id, t0, response, exchange, app) },
            work,
        )
    }

    private fun ingestRequest(
        scenario: LsdScenario,
        request: ServerHttpRequest,
        names: ParticipantNames,
        caller: String,
        id: String,
        body: ByteArray?,
    ) = guarded(Unit) {
        val query = request.uri.rawQuery?.let { "?$it" } ?: ""
        scenario.ingest(
            Interaction
                .builder(InteractionKind.REQUEST, caller, names.app, "${request.method.name()} ${request.path.value()}$query")
                .interactionId(id)
                .trace(Trace(scenario.correlationId, id, request.headers.getFirst(LsdInboundFilter.PARENT_SPAN_HEADER)))
                .source(CallIds.SOURCE)
                .startedAt(Instant.now())
                .data(body?.let { Bodies.read(it, request.headers.contentType?.toString()) } ?: InboundParts.of(request)?.parts)
                .headers(flatten(request.headers))
                .build(),
        )
    }

    private fun reply(
        scenario: LsdScenario,
        names: ParticipantNames,
        caller: String,
        id: String,
        t0: Long,
        status: Int?,
        data: Any?,
        headers: Map<String, String>,
    ) = guarded(Unit) {
        // No status means the client went away (or the test stopped waiting) before the app
        // answered: none was sent, so none is made up. "cancelled" is not an HTTP code or an
        // error word, so it is neither drawn red nor counted as an error; a test that gave up
        // fails on its own.
        scenario.ingest(
            Interaction
                .builder(InteractionKind.RESPONSE, names.app, caller, status?.let(::statusLabel) ?: CANCELLED)
                .status(status?.toString() ?: CANCELLED)
                .replyTo(id)
                .source(CallIds.SOURCE)
                .durationMs((System.nanoTime() - t0) / 1_000_000.0)
                .data(data)
                .headers(headers)
                .build(),
        )
    }

    private fun finish(
        failure: Throwable?,
        cancelled: Boolean,
        done: AtomicBoolean,
        scenario: LsdScenario,
        names: ParticipantNames,
        caller: String,
        id: String,
        t0: Long,
        response: TappedResponse,
        exchange: ServerWebExchange,
        app: AppRequest?,
    ) {
        if (!done.compareAndSet(false, true)) return
        // The request is left once its reply is drawn, so the test listener can wait for it (see SpringScenarios.settle).
        var leaveNow = true
        // What the app scenario ends with: whatever happens drawing the reply, it ends (see AppRequest.end).
        var replied: Int? = null
        try {
            guarded(Unit) {
                // A failed handler's reply is what the app's error handling writes after this
                // filter has seen the error: drawn, status and body, as it is written.
                if (failure != null && !cancelled) {
                    val capture = ErrorCapturingResponse.of(exchange.response)
                    if (capture != null && !capture.isCommitted) {
                        capture.arm { status, data, headers ->
                            try {
                                reply(scenario, names, caller, id, t0, status, data, headers)
                                SpringScenarios.leave(scenario, id)
                            } finally {
                                // What the app's error handling made of it: a 4xx is a reply, a 5xx an error.
                                app?.end(failure.takeIf { status >= SERVER_ERROR && it !is ErrorResponse }, status)
                            }
                        }
                        leaveNow = false
                        return@guarded
                    }
                }
                val set = response.statusCode?.value() ?: 200
                val status =
                    when {
                        failure is ErrorResponse -> failure.statusCode.value()
                        failure != null && set < 400 -> 500
                        else -> set
                    }
                replied = status
                val data =
                    when {
                        cancelled -> response.streamed()
                        failure != null -> failure.toString()
                        else -> response.body()
                    }
                reply(scenario, names, caller, id, t0, if (cancelled) null else status, data, flatten(response.headers))
            }
        } finally {
            if (leaveNow) {
                SpringScenarios.leave(scenario, id)
                app?.end(
                    failure.takeIf { (replied ?: SERVER_ERROR) >= SERVER_ERROR && it !is ErrorResponse },
                    replied,
                    cancelled = cancelled,
                    closedEarly = response.bodyCut,
                )
            }
        }
    }

    /**
     * Subscribes to the handler with the request on this thread, so what a handler runs before its
     * first thread hop (a blocking repository call in `Mono.fromCallable`, say) finds it even while
     * the scenario serves other requests. After a hop, Reactor's context carries it (see [LsdReactor]).
     */
    private class ServedOnThisThread(
        private val source: Mono<Void>,
        private val work: SpringScenarios.Current,
    ) : Mono<Void>() {
        override fun subscribe(actual: CoreSubscriber<in Void>) = SpringScenarios.within(work) { source.subscribe(actual) }
    }

    private companion object {
        /** The status and label of a reply the client never waited for. */
        const val CANCELLED = "cancelled"

        private const val SERVER_ERROR = 500
    }
}

internal fun flatten(headers: HttpHeaders): Map<String, String> =
    headers
        .headerNames()
        .filterNot(CallIds::isOwnHeader)
        .associateWith { headers.getValuesAsList(it).joinToString(", ") }

/** The request with the body read up front, handed to the app again as one buffer. */
private class ReplayedRequest(
    delegate: ServerHttpRequest,
    private val bytes: ByteArray,
) : ServerHttpRequestDecorator(delegate) {
    override fun getBody(): Flux<DataBuffer> =
        Flux.defer {
            if (bytes.isEmpty())
                Flux.empty()
            else
                Flux.just(
                    org.springframework.core.io.buffer.DefaultDataBufferFactory.sharedInstance
                        .wrap(bytes),
                )
        }
}

/**
 * The response, copying what the app writes on its way to the client. An event stream (SSE) is
 * not kept, only counted, with its first few events (see [SseTap]).
 */
private class TappedResponse(
    delegate: ServerHttpResponse,
) : ServerHttpResponseDecorator(delegate) {
    private val tap = BodyTap()
    private val sse = SseTap()

    private val streaming: Boolean get() = BodyCapture.isEventStream(headers.contentType?.toString())

    /** The body as it should be drawn. */
    fun body(): Any? = if (streaming) sse.summary() else tap.read(headers.contentType?.toString())

    /** What a stream the client walked away from had sent so far; nothing for any other body. */
    fun streamed(): Any? = if (streaming) sse.summary() else null

    private fun copy(buffer: DataBuffer) {
        if (streaming) guarded(Unit) { sse.copy(buffer) } else tap.copy(buffer)
    }

    /**
     * True once the server stopped taking the body before it had all been written: the reply was cut short.
     * (The server may then complete the exchange as if all was well, so this is the only sign of it.)
     */
    @Volatile
    var bodyCut = false
        private set

    override fun writeWith(body: Publisher<out DataBuffer>): Mono<Void> =
        super.writeWith(Flux.from(body).doOnNext(::copy).doOnCancel { bodyCut = true })

    override fun writeAndFlushWith(body: Publisher<out Publisher<out DataBuffer>>): Mono<Void> =
        super.writeAndFlushWith(
            Flux
                .from(body)
                .map { chunk -> Flux.from(chunk).doOnNext(::copy).doOnCancel { bodyCut = true } }
                .doOnCancel { bodyCut = true },
        )
}
