package io.github.lsdconsulting.lsd.mono.springboot

import io.github.lsdconsulting.lsd.mono.jvm.Interaction
import io.github.lsdconsulting.lsd.mono.jvm.InteractionKind
import io.github.lsdconsulting.lsd.mono.jvm.LsdHeaders
import io.github.lsdconsulting.lsd.mono.jvm.LsdScenario
import io.github.lsdconsulting.lsd.mono.jvm.adapter.CallIds
import io.github.lsdconsulting.lsd.mono.jvm.domain.Trace
import io.github.lsdconsulting.lsd.mono.springboot.SpringScenarios.guarded
import jakarta.servlet.AsyncEvent
import jakarta.servlet.AsyncListener
import jakarta.servlet.DispatcherType
import jakarta.servlet.FilterChain
import jakarta.servlet.RequestDispatcher
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletRequestEvent
import jakarta.servlet.ServletRequestListener
import jakarta.servlet.ServletRequestWrapper
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Draws every request the app serves during a test: `Client → Orders: POST /orders`, and the
 * reply with its status and latency. Outside a test (no scenario running) it passes straight through.
 *
 * The response is written through to the client as the app writes it, with the first
 * [Bodies.LIMIT] bytes copied for the diagram, so a stream (SSE, a `ResponseBodyEmitter`) reaches
 * the client as it is sent and is drawn, once it ends, as a count of its events and the first few.
 * A request the app serves asynchronously is answered when it completes. A multipart request is
 * drawn as its parts (names, file names, types and sizes), read through the servlet's own part
 * parsing, never their contents.
 *
 * When the handler fails, by an exception or `sendError`, the reply is what the app's error page
 * (Spring Boot's `/error`) writes: the filter also sees that error dispatch, and draws the reply
 * once it is written.
 */
internal class LsdInboundFilter(
    private val names: ParticipantNames,
    private val readParts: Boolean = true,
) : OncePerRequestFilter() {
    override fun shouldNotFilterErrorDispatch(): Boolean = false

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        if (request.dispatcherType == DispatcherType.ERROR) {
            errorPage(request, response, chain)
            return
        }
        // Once the reply is committed (a stream, say) and the request then fails, as when the caller went away,
        // the container can only include the error page: that is the same request, not a new one to draw.
        if (request.dispatcherType == DispatcherType.INCLUDE &&
            request.getAttribute(RequestDispatcher.ERROR_EXCEPTION) != null
        ) {
            chain.doFilter(request, response)
            return
        }
        var app: AppRequest? = null
        val scenario =
            guarded(null) { SpringScenarios.resolve(request.getHeader(LsdHeaders.SCENARIO)) }
                // Nothing owns this request: in app mode it is a scenario of its own (see AppRequest).
                ?: guarded(null) { AppRequest.begin(request.method, request.requestURI) }?.also { app = it }?.scenario
        if (scenario == null) {
            chain.doFilter(request, response)
            return
        }
        // A RestTestClient bound in the JVM drew this call already: serve it under its id, draw nothing.
        val drawn = guarded(null) { ClientDrawnCalls.drawnByClient(request.getHeader(ClientDrawnCalls.HEADER)) }
        if (drawn != null) {
            SpringScenarios.enter(scenario, drawn)
            try {
                SpringScenarios.within(SpringScenarios.Current(scenario, drawn)) { chain.doFilter(request, response) }
            } finally {
                SpringScenarios.leave(scenario, drawn)
                // The client drew this one, so there is no reply to draw: the request is over with the chain.
                app?.end(null, null)
            }
            return
        }
        val cached = guarded(request) { CachedBodyRequest.of(request) }
        val tee = TeeResponse(response)
        val id = CallIds.newId()
        val caller = request.getHeader(SpringScenarios.CALLER_HEADER)?.takeIf { it.isNotBlank() } ?: names.client
        val started = Instant.now()
        val t0 = System.nanoTime()
        guarded(Unit) {
            val query = request.queryString?.let { "?$it" } ?: ""
            scenario.ingest(
                Interaction
                    .builder(InteractionKind.REQUEST, caller, names.app, "${request.method} ${request.requestURI}$query")
                    .interactionId(id)
                    .trace(Trace(scenario.correlationId, id, request.getHeader(PARENT_SPAN_HEADER)))
                    .source(CallIds.SOURCE)
                    .startedAt(started)
                    .data((cached as? CachedBodyRequest)?.let { Bodies.read(it.body, request.contentType) } ?: parts(request))
                    .headers(
                        request.headerNames
                            .toList()
                            .filterNot(CallIds::isOwnHeader)
                            .associateWith { request.getHeader(it) ?: "" },
                    ).build(),
            )
        }
        val reply = Reply(scenario, id, caller, t0, tee, app)
        SpringScenarios.enter(scenario, id)
        var failure: Throwable? = null
        try {
            // On this thread, and on any pool its work is handed to, calls are this request's.
            SpringScenarios.within(SpringScenarios.Current(scenario, id)) { chain.doFilter(cached, tee) }
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            SpringScenarios.leave(scenario, id)
            guarded(Unit) { finish(request, reply, failure) }
        }
    }

    /** Draws the reply now, or says when it will be: once an async request completes, or once the error page is written. */
    private fun finish(
        request: HttpServletRequest,
        reply: Reply,
        failure: Throwable?,
    ) {
        val tee = reply.tee
        if (failure == null && request.isAsyncStarted) {
            request.asyncContext.addListener(reply)
            return
        }
        // After a sendError the container reports the response committed, but its error page is still to come.
        val toErrorPage = tee.errorSent || (failure != null && !tee.isCommitted)
        if (toErrorPage && !Mock.isMock(request)) {
            // The container sends the request to the error page next; the reply is drawn from there.
            reply.failure = failure
            request.setAttribute(PENDING_REPLY, reply)
            return
        }
        reply.draw(failure)
    }

    /** The error page for a request whose handler failed: its reply is drawn once the page is written. */
    private fun errorPage(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        val pending = request.getAttribute(PENDING_REPLY) as? Reply
        if (pending == null) {
            chain.doFilter(request, response)
            return
        }
        request.removeAttribute(PENDING_REPLY)
        val tee = guarded<HttpServletResponse>(response) { TeeResponse(response) }
        try {
            chain.doFilter(request, tee)
        } finally {
            guarded(Unit) { if (tee is TeeResponse) pending.draw(null, tee) else pending.draw(pending.failure) }
        }
    }

    /** The parts of a multipart request, through the servlet's own parsing (which the app's then reuses). */
    private fun parts(request: HttpServletRequest): Any? {
        if (!readParts || request.contentType?.let(Streams::isMultipart) != true) return null
        return guarded(null) {
            val parts = request.parts.map { Streams.part(it.name, it.submittedFileName, it.contentType, it.size) }
            Streams.parts(parts, truncated = false)
        }
    }

    /** One request's reply: drawn once, from wherever the request ends. */
    private inner class Reply(
        val scenario: LsdScenario,
        val id: String,
        val caller: String,
        val t0: Long,
        val tee: TeeResponse,
        /** Set when this request is a scenario of its own, in app mode: it ends with the reply. */
        val app: AppRequest? = null,
    ) : AsyncListener {
        private val drawn = AtomicBoolean()

        @Volatile var failure: Throwable? = null

        @Volatile private var asyncFailure: Throwable? = null

        fun draw(
            failure: Throwable?,
            written: TeeResponse = tee,
        ) {
            if (!drawn.compareAndSet(false, true)) return
            val status = if (failure != null && written.status < 400) 500 else written.status
            guarded(Unit) {
                scenario.ingest(
                    Interaction
                        .builder(InteractionKind.RESPONSE, names.app, caller, statusLabel(status))
                        .status(status.toString())
                        .replyTo(id)
                        .source(CallIds.SOURCE)
                        .durationMs((System.nanoTime() - t0) / 1_000_000.0)
                        .data(failure?.toString() ?: written.body())
                        .headers(written.headerNames.associateWith { written.getHeader(it) ?: "" })
                        .build(),
                )
            }
            // The error page's reply carries no exception, but the request that led to it did.
            app?.end(failure ?: this.failure, status)
        }

        override fun onComplete(event: AsyncEvent) = draw(asyncFailure)

        override fun onTimeout(event: AsyncEvent) = Unit

        override fun onError(event: AsyncEvent) {
            asyncFailure = event.throwable
        }

        override fun onStartAsync(event: AsyncEvent) {
            event.asyncContext.addListener(this)
        }
    }

    /**
     * Draws a reply that was waiting for an error page the container never rendered (one with no
     * error page at all), as the request ends.
     */
    internal class PendingReplies : ServletRequestListener {
        override fun requestDestroyed(event: ServletRequestEvent) {
            guarded(Unit) { (event.servletRequest.getAttribute(PENDING_REPLY) as? Reply)?.let { it.draw(it.failure) } }
        }
    }

    internal companion object {
        /** Sent by our client interceptor, so a call into another instrumented app nests under its caller. */
        const val PARENT_SPAN_HEADER: String = LsdHeaders.PARENT_SPAN

        /** A failed request's reply, waiting for the error page. */
        val PENDING_REPLY: String = LsdInboundFilter::class.java.name + ".pendingReply"
    }
}

/** MockMvc runs no error page and no request listeners: what the handler left is the reply. */
private object Mock {
    fun isMock(request: ServletRequest): Boolean {
        var current: ServletRequest? = request
        while (current != null) {
            if (current.javaClass.name.startsWith("org.springframework.mock.web.")) return true
            current = (current as? ServletRequestWrapper)?.request
        }
        return false
    }
}
