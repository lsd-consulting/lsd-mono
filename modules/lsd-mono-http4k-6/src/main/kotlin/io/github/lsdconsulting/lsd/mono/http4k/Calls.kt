package io.github.lsdconsulting.lsd.mono.http4k

import io.github.lsdconsulting.lsd.mono.jvm.LsdContext
import io.github.lsdconsulting.lsd.mono.jvm.LsdHeaders
import io.github.lsdconsulting.lsd.mono.jvm.LsdScenario
import io.github.lsdconsulting.lsd.mono.jvm.adapter.CallIds
import io.github.lsdconsulting.lsd.mono.jvm.adapter.CaptureGuard
import org.http4k.core.HttpMessage
import org.http4k.core.Request
import org.http4k.core.Status
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A call a client filter is making, until a server filter in this JVM takes it over. The server
 * draws a call it serves (it knows its own name); the client draws only one nobody else drew.
 */
internal class PendingCall(
    val id: String,
    val scenario: LsdScenario,
    val caller: String,
    val parent: String?,
) {
    private val taken = AtomicBoolean()

    /** True once, for the server filter that draws this call. */
    fun take(): Boolean = taken.compareAndSet(false, true)

    val isTaken: Boolean get() = taken.get()
}

/** A request a server filter is serving on this thread: who the app is, and the span it opened. */
internal class Serving(
    val scenario: LsdScenario,
    val app: String,
    val spanId: String,
    val passed: Request,
)

internal object Calls {
    /** Who made a call, so the app's server filter names its caller (another app's client filter). */
    const val CALLER_HEADER: String = LsdHeaders.CALLER

    /** The span a call was made under, so the request it starts nests under the one it serves. */
    const val PARENT_SPAN_HEADER: String = LsdHeaders.PARENT_SPAN

    val guard: CaptureGuard = CaptureGuard("http4k", "io.github.lsdconsulting.lsd.mono.http4k")

    val lsd: LsdContext get() = LsdContext.instance

    /** Calls made in this JVM that a server filter may still take over, by [LsdHeaders.CALL]. */
    val pending: MutableMap<String, PendingCall> = ConcurrentHashMap()

    /** The call a client filter is making on this thread: an in-memory handler serves it here. */
    val pendingHere: ThreadLocal<PendingCall?> = ThreadLocal()

    val serving: ThreadLocal<Serving?> = ThreadLocal()

    /** The scenario and caller a handshake or request belongs to, or null if none is running. */
    class Inbound(
        val scenario: LsdScenario,
        val id: String,
        val caller: String,
        val parent: String?,
    )

    fun inbound(request: Request, client: String): Inbound? {
        val call =
            pendingHere.get()?.takeIf { it.take() }
                ?: request.header(LsdHeaders.CALL)?.let { pending[it] }?.takeIf { it.take() }
        if (call != null) return Inbound(call.scenario, call.id, call.caller, call.parent)
        val scenario =
            lsd.findScenarioByHeader(request.header(LsdHeaders.SCENARIO))
                ?: lsd.runningScenario()
                ?: return null
        val caller = request.header(CALLER_HEADER)?.takeIf { it.isNotBlank() } ?: client
        return Inbound(scenario, CallIds.newId(), caller, request.header(PARENT_SPAN_HEADER))
    }

    /** The message's headers as drawn: ours left out, repeated names joined. */
    fun headers(message: HttpMessage): Map<String, String> =
        message.headers
            .filterNot { CallIds.isOwnHeader(it.first) }
            .groupBy({ it.first }, { it.second ?: "" })
            .mapValues { (_, values) -> values.joinToString(", ") }

    /** `GET /orders?page=2`. */
    fun label(request: Request): String = CallIds.label(request.method.name, request.uri.path, request.uri.query)

    /** `201 Created`. */
    fun statusLabel(status: Status): String = CallIds.statusLabel(status.code, status.description)

    /** Capture never breaks the app: a failure leaves the event out, with one warning. */
    inline fun <T> guarded(
        fallback: T,
        block: () -> T,
    ): T = guard.guarded(fallback, block)
}
