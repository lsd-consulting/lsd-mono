package io.github.lsdconsulting.lsd.mono.jvm

import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps a failure inside capture out of the application under test (#49): see [guarded]. Each
 * kind of failure is warned about once, with its stack trace, and logged at DEBUG after that.
 */
internal class CaptureGuard {
    /** The kinds of capture that have failed, so each is warned about once. */
    private val droppedKinds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Run [block], a capture an interceptor may make from inside the application under test.
     * If it fails, log and return [fallback] instead of throwing into the application: the
     * diagram is short of what failed, the request still succeeds (#49). The first failure
     * of each [kind] is a WARNING with its stack trace, later ones DEBUG. A
     * [VirtualMachineError] (out of memory, stack overflow) still propagates.
     *
     * Not used for the test DSL ([CaptureBlock] misuse, a note over nobody, scenario lifecycle),
     * where a mistake is in the test itself and should fail it.
     */
    fun <T> guarded(
        kind: String,
        fallback: () -> T,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (e: VirtualMachineError) {
            throw e
        } catch (e: Throwable) {
            CaptureLog.dropped(kind, e, first = droppedKinds.add(kind))
            fallback()
        }
}
