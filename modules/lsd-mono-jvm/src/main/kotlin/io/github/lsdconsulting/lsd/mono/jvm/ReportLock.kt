package io.github.lsdconsulting.lsd.mono.jvm

import java.util.concurrent.TimeUnit

/**
 * The report lock of one [LsdContext]: the monitor that guards its report-level state (running and
 * completed scenarios, participants, written reports and app mode's background scenarios), and the
 * condition that report writing waits on. Every collaborator that shares that state synchronizes on
 * this one object, so their steps never interleave. Reentrant, as `synchronized` is.
 *
 * [signal] and the waits must be called with the lock held (`synchronized(lock) { … }`), as
 * [Object.notifyAll] and [Object.wait] require. A wait releases the lock until it is woken.
 */
internal class ReportLock {
    /** Wakes every thread waiting in [awaitWhile], so each checks its condition again. Call with the lock held. */
    fun signal() = monitor().notifyAll()

    /**
     * Waits, releasing the lock, for as long as [condition] holds. Call with the lock held. If the
     * thread is interrupted, its interrupt flag is set again and an [IllegalStateException] naming
     * [waitingFor] is thrown.
     */
    fun awaitWhile(
        waitingFor: String,
        condition: () -> Boolean,
    ) {
        while (condition()) wait(waitingFor, nanos = null)
    }

    /**
     * [awaitWhile], but for at most [timeoutMillis]. True when [condition] stopped holding, false
     * when the time ran out first, so the caller can give up rather than wait for ever.
     */
    fun awaitWhile(
        timeoutMillis: Long,
        waitingFor: String,
        condition: () -> Boolean,
    ): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (condition()) {
            val left = deadline - System.nanoTime()
            if (left <= 0) return false
            wait(waitingFor, left)
        }
        return true
    }

    private fun wait(
        waitingFor: String,
        nanos: Long?,
    ) {
        try {
            if (nanos == null) monitor().wait() else monitor().wait(nanos / 1_000_000, (nanos % 1_000_000).toInt())
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("Interrupted while waiting for $waitingFor", e)
        }
    }

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private fun monitor(): java.lang.Object = this as java.lang.Object

    override fun toString(): String = "ReportLock"
}
