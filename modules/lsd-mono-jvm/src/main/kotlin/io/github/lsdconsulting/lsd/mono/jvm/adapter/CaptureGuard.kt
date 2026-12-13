@file:OptIn(InternalLsdApi::class)

package io.github.lsdconsulting.lsd.mono.jvm.adapter

import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import java.lang.System.Logger.Level
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Capture never breaks the app: [guarded] runs a capture step and, when it fails, leaves the event
 * out with one warning per adapter (later failures are logged at DEBUG). An [OutOfMemoryError] or
 * other [VirtualMachineError] still propagates, and a swallowed interrupt keeps the thread marked.
 *
 * [framework] names the adapter in the message (`lsd-mono ktor capture failed`); [loggerName] is
 * the logger it writes to. With [rethrowCancellation] (Ktor), a [CancellationException] is a
 * coroutine being cancelled: that is the app's to see, not ours to swallow.
 *
 * [guarded] is inline over internal state, so adapters must come from the same release as core.
 */
@InternalLsdApi
public class CaptureGuard(
    private val framework: String,
    loggerName: String,
    @PublishedApi internal val rethrowCancellation: Boolean = false,
) {
    private val log = System.getLogger(loggerName)
    private val warned = AtomicBoolean()

    /** [block]'s value, or [fallback] (with a warning) when it fails. */
    public inline fun <T> guarded(
        fallback: T,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (e: VirtualMachineError) {
            throw e
        } catch (e: Throwable) {
            if (rethrowCancellation && e is CancellationException) throw e
            // Swallowing an interrupt would hide it from the app: keep the thread marked.
            if (e is InterruptedException) Thread.currentThread().interrupt()
            warnOnce(e)
            fallback
        }

    /** Logs [e]: at WARNING the first time, then at DEBUG. */
    public fun warnOnce(e: Throwable) {
        if (warned.compareAndSet(false, true)) {
            log.log(Level.WARNING, "lsd-mono $framework capture failed; the event is left out of the diagram", e)
        } else {
            log.log(Level.DEBUG, "lsd-mono $framework capture failed", e)
        }
    }
}
