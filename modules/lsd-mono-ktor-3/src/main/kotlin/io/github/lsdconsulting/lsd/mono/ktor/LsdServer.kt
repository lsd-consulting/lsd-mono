@file:JvmName("LsdServer")

package io.github.lsdconsulting.lsd.mono.ktor

import io.github.lsdconsulting.lsd.mono.jvm.Interaction
import io.github.lsdconsulting.lsd.mono.jvm.InteractionKind
import io.github.lsdconsulting.lsd.mono.jvm.LsdHeaders
import io.github.lsdconsulting.lsd.mono.jvm.LsdScenario
import io.github.lsdconsulting.lsd.mono.jvm.Trace
import io.github.lsdconsulting.lsd.mono.jvm.adapter.BodyCapture
import io.github.lsdconsulting.lsd.mono.jvm.adapter.CallIds
import io.github.lsdconsulting.lsd.mono.jvm.domain.ScenarioError
import io.github.lsdconsulting.lsd.mono.jvm.domain.Status
import io.github.lsdconsulting.lsd.mono.ktor.Calls.guarded
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.ApplicationPlugin
import io.ktor.server.application.Hook
import io.ktor.server.application.PipelineCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.ResponseBodyReadyForSend
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.queryString
import io.ktor.util.AttributeKey
import io.ktor.util.pipeline.PipelinePhase
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ClosedByteChannelException
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.KtorDsl
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/** Settings for the [Lsd] server plugin. */
@KtorDsl
public class LsdConfig {
    /** The app on the diagram: requests are drawn to it, and its own calls from it. */
    public var app: String = LsdKtor.DEFAULT_APP

    /** Who a request comes from when no client plugin in this JVM says (a test, say). */
    public var client: String = LsdKtor.DEFAULT_CLIENT

    /** How many messages each WebSocket draws; the rest are counted in a note when it closes. */
    public var messagesShown: Int = LsdKtor.DEFAULT_MESSAGES_SHOWN
}

/**
 * Draws each call the app serves, from its caller to [LsdConfig.app], with the request and reply
 * bodies, the status, and an exception that fails the call; and each WebSocket the app serves,
 * from the handshake to the close. The call belongs to the scenario a client plugin in this JVM
 * is calling from, the one named by the `lsd-scenario` header, or the only one running; with
 * none it passes through untouched, unless app mode is on (`lsd.mono.app.mode`, experimental):
 * then each such call is a scenario of its own, titled `GET /orders` after the method and the
 * path (the route template is not known yet when the call arrives), and completed when the
 * call is done. While the app serves it the scenario is bound to the
 * coroutine, so calls through an `HttpClient` with [LsdClient] are drawn from the app, nested
 * under this one.
 *
 * ```kotlin
 * install(Lsd) { app = "Shop" }
 * ```
 */
public val Lsd: ApplicationPlugin<LsdConfig> =
    createApplicationPlugin("Lsd", ::LsdConfig) {
        require(pluginConfig.messagesShown >= 0) { "messagesShown must not be negative" }
        val server = ServerCapture(pluginConfig.app, pluginConfig.client, pluginConfig.messagesShown)
        on(ServeHook) { call, proceed -> server.serve(call, proceed) }
        on(ResponseBodyReadyForSend) { call, content -> server.ready(call, content)?.let { transformBodyTo(it) } }
    }

/**
 * Runs the rest of the call (routing, the handler, other plugins) inside the handler given, in a
 * phase before every other: before StatusPages' whichever was installed first, so an exception
 * reaches it only when nothing inside turned it into a reply.
 */
private object ServeHook : Hook<suspend (PipelineCall, suspend () -> Unit) -> Unit> {
    private val phase = PipelinePhase("LsdServe")

    override fun install(
        pipeline: ApplicationCallPipeline,
        handler: suspend (PipelineCall, suspend () -> Unit) -> Unit,
    ) {
        pipeline.insertPhaseBefore(pipeline.items.first(), phase)
        pipeline.intercept(phase) { handler(context) { proceed() } }
    }
}

internal class ServerCapture(
    private val app: String,
    private val client: String,
    private val shown: Int,
) {
    internal class Inbound(
        val scenario: LsdScenario,
        val id: String,
        val caller: String,
        val parent: String?,
        /** Set when the plugin began [scenario] itself, in app mode: the title it was begun and is completed under. */
        val appTitle: String? = null,
        /** Shared with the client plugin of a call it took, so exactly one of them draws the reply. */
        val replied: AtomicBoolean = AtomicBoolean(),
    ) {
        val t0: Long = System.nanoTime()

        /** The status of the reply, once there is one. */
        @Volatile var status: HttpStatusCode? = null

        private val served = AtomicBoolean()
        private val drawn = AtomicBoolean()
        private val ended = AtomicBoolean()

        @Volatile private var failure: Throwable? = null

        /** A streamed reply was cut short (the caller went away, or writing it failed). */
        @Volatile private var closedEarly = false

        /** The rest of the call has run: it ended with [failure], or normally. */
        fun served(failure: Throwable?) {
            this.failure = failure
            served.set(true)
            // A call that failed or had no reply to draw will not draw one later.
            if (failure != null || !replied.get()) drawn.set(true)
            end()
        }

        /** The reply is drawn, or for a WebSocket the session has closed. */
        fun drawn(closedEarly: Boolean = false) {
            if (closedEarly) this.closedEarly = true
            drawn.set(true)
            end()
        }

        /**
         * Completes the scenario this plugin began, once the call has run and its reply is drawn,
         * whichever comes last (a streamed body is written after the handler returns).
         */
        private fun end() {
            val title = appTitle ?: return
            if (served.get() && drawn.get() && ended.compareAndSet(false, true)) guarded(Unit) { complete(title) }
        }

        private fun complete(title: String) {
            val failure = failure
            val status = status
            when {
                failure != null && wentAway(failure) -> scenario.complete(title, "The caller went away before the app replied.", Status.WARN)
                failure != null -> scenario.complete(title, null, Status.ERROR, ScenarioError.of(failure.javaClass.simpleName, failure))
                status != null && status.value >= SERVER_ERROR ->
                    scenario.complete(title, null, Status.ERROR, ScenarioError.of("Server error", "The app replied ${Calls.statusLabel(status)}", null))
                closedEarly -> scenario.complete(title, "The reply was cut short before its end.", Status.WARN)
                else -> scenario.complete(title)
            }
        }
    }

    suspend fun serve(
        call: PipelineCall,
        proceed: suspend () -> Unit,
    ) {
        val inbound = guarded(null) { inbound(call) } ?: return proceed()
        call.attributes.put(INBOUND, inbound)
        val started = Instant.now()
        val data = guarded(null) { requestBody(call) }
        guarded(Unit) {
            inbound.scenario.ingest(
                Interaction
                    .builder(
                        InteractionKind.REQUEST,
                        inbound.caller,
                        app,
                        CallIds.label(call.request.httpMethod.value, call.request.path(), call.request.queryString()),
                    ).interactionId(inbound.id)
                    .trace(Trace(inbound.scenario.correlationId, inbound.id, inbound.parent))
                    .source(CallIds.SOURCE)
                    .startedAt(started)
                    .data(data)
                    .headers(Calls.headers(call.request.headers))
                    .build(),
            )
        }
        var failure: Throwable? = null
        try {
            withContext(ServingElement(Serving(inbound.scenario, app) { inbound.id })) { proceed() }
        } catch (e: Throwable) {
            failure = e
            // Nothing inside the plugin (StatusPages, say) turned it into a reply: the exception is
            // the reply. A cancelled call (the caller went away) has none here: a client plugin in
            // this JVM draws the failure it saw instead.
            if (e !is CancellationException && inbound.replied.compareAndSet(false, true)) {
                reply(inbound, CallIds.elapsedMs(inbound.t0), "error", e.javaClass.simpleName, e.toString(), null)
            }
            throw e
        } finally {
            inbound.served(failure)
        }
    }

    private fun inbound(call: ApplicationCall): Inbound? {
        val headers = call.request.headers
        val pending = headers[LsdHeaders.CALL]?.let { Calls.pending[it] }?.takeIf { it.take(app) }
        if (pending != null) return Inbound(pending.scenario, pending.id, pending.caller, pending.parent, replied = pending.replied)
        val lsd = Calls.lsd
        // runningScenario() does not count app mode's scenarios, so it is never another request's.
        val found = lsd.findScenarioByHeader(headers[LsdHeaders.SCENARIO]) ?: lsd.runningScenario()
        val caller = headers[Calls.CALLER_HEADER]?.takeIf { it.isNotBlank() } ?: client
        val parent = headers[Calls.PARENT_SPAN_HEADER]
        if (found != null) return Inbound(found, CallIds.newId(), caller, parent)
        val title = appTitle(call)
        val begun = lsd.beginAppScenario(title) ?: return null
        return Inbound(begun, CallIds.newId(), caller, parent, title)
    }

    /** `GET /orders`: the method and the path, without the query. Kept short, as a path may be anything. */
    private fun appTitle(call: ApplicationCall): String =
        CallIds.label(call.request.httpMethod.value, call.request.path(), "").take(MAX_TITLE)

    /**
     * The request body as drawn. One of known length up to the limit is read now, and the app is
     * handed the same bytes; anything else is summarised and left for the app to read.
     */
    @OptIn(InternalAPI::class)
    private suspend fun requestBody(call: PipelineCall): Any? {
        val headers = call.request.headers
        val contentType = headers[HttpHeaders.ContentType]
        val length = headers[HttpHeaders.ContentLength]?.toLongOrNull()
        val encoding = Bodies.encoding(headers)
        BodyCapture.summary(contentType, encoding, length)?.let { return it.value }
        if (length == null) return if (headers[HttpHeaders.TransferEncoding] == null) null else BodyCapture.unknownLength(contentType)
        val head = Bodies.readHead(call.request.receiveChannel(), length.toInt())
        // Hand the app the same bytes, or the same failure, as if it had read them itself.
        call.request.setReceiveChannel(head.fold({ ByteReadChannel(it) }, { e -> ByteChannel().also { it.cancel(e) } }))
        return head.getOrNull()?.let { BodyCapture.show(it, null, contentType) }
    }

    /** The reply, drawn once: now, or once a streamed body has been written. */
    fun ready(
        call: ApplicationCall,
        content: OutgoingContent,
    ): OutgoingContent? {
        val inbound = call.attributes.getOrNull(INBOUND) ?: return null
        if (!inbound.replied.compareAndSet(false, true)) return null
        val durationMs = CallIds.elapsedMs(inbound.t0)
        val status = call.response.status() ?: content.status ?: HttpStatusCode.OK
        val headers = guarded(null) { Calls.headers(call.response.headers.allValues(), content.headers, contentHeaders(content)) }
        val label = Calls.statusLabel(status)
        inbound.status = status
        if (content is OutgoingContent.ProtocolUpgrade) {
            reply(inbound, durationMs, status.value.toString(), label, null, headers)
            // A WebSocket's scenario goes on until its session ends: ServerSockets says when.
            val tapped = if (content.javaClass.name == WEB_SOCKET_UPGRADE) guarded(null) { ServerSockets.tap(content, inbound, app, shown) } else null
            if (tapped == null) inbound.drawn()
            return tapped
        }
        val encoding = Bodies.encoding(content.headers) ?: BodyCapture.encoding(call.response.headers[HttpHeaders.ContentEncoding])
        return Bodies.respond(content, encoding) { data, closedEarly ->
            reply(inbound, durationMs, status.value.toString(), label, data, headers)
            inbound.drawn(closedEarly)
        }
    }

    private fun contentHeaders(content: OutgoingContent): Headers =
        Headers.build {
            content.contentType?.let { append(HttpHeaders.ContentType, it.toString()) }
            content.contentLength?.let { append(HttpHeaders.ContentLength, it.toString()) }
        }

    private fun reply(
        inbound: Inbound,
        durationMs: Double,
        status: String,
        label: String,
        data: Any?,
        headers: Map<String, String>?,
    ) = guarded(Unit) {
        inbound.scenario.ingest(
            Interaction
                .builder(InteractionKind.RESPONSE, app, inbound.caller, label)
                .status(status)
                .replyTo(inbound.id)
                .source(CallIds.SOURCE)
                .durationMs(durationMs)
                .data(data)
                .headers(headers)
                .build(),
        )
    }

    companion object {
        private const val SERVER_ERROR = 500
        private const val MAX_TITLE = 200
        private const val MAX_CAUSES = 8
        private const val CHANNEL_WRITE_EXCEPTION = "io.ktor.util.cio.ChannelWriteException"
        private val GONE = listOf("Broken pipe", "Connection reset", "Connection closed")
        val INBOUND: AttributeKey<Inbound> = AttributeKey("lsd-mono.inbound")

        /**
         * The caller went away: the call was cancelled, or writing the reply failed because the
         * connection is gone (Ktor's channel write exceptions, a broken pipe, a reset connection).
         */
        private fun wentAway(e: Throwable): Boolean =
            generateSequence(e) { it.cause?.takeIf { cause -> cause !== it } }.take(MAX_CAUSES).any { cause ->
                cause is CancellationException ||
                    cause is ClosedByteChannelException ||
                    // By name, so this module needs no dependency on the jar that holds it.
                    cause.javaClass.name == CHANNEL_WRITE_EXCEPTION ||
                    (cause is IOException && GONE.any { it in cause.message.orEmpty() })
            }

        /** By name, so an app without Ktor's WebSockets never loads [ServerSockets]. */
        const val WEB_SOCKET_UPGRADE: String = "io.ktor.server.websocket.WebSocketUpgrade"
    }
}
