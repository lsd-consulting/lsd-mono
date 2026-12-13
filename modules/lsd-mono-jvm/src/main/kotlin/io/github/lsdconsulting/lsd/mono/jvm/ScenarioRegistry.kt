package io.github.lsdconsulting.lsd.mono.jvm

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The scenarios of one [LsdContext]: the running ones by key, the default scenario for unbound
 * captures, and which scenario each thread is bound to. [lock] is the context's report lock, so
 * starting a scenario and taking over the default scenario's captures stay atomic with the rest
 * of the context's report state.
 */
internal class ScenarioRegistry(
    private val lock: Any,
    /** Makes the scenarios registered here: the context's own, so this class does not depend on it. */
    private val newScenario: ScenarioFactory,
) {
    private val sequence = AtomicLong()
    private val active = ConcurrentHashMap<String, LsdScenario>()
    private val completing = ConcurrentHashMap.newKeySet<LsdScenario>()
    private val bound = ThreadBindings()

    /** Unbound captures with no scenario running. Completed by `completeScenario`, as before. */
    val defaultScenario = newScenario.create(key = "", reportKey = null, sequence = 0, background = false)

    @Volatile
    private var warnedAmbiguous = false

    fun begin(
        reportKey: String?,
        key: String,
        bindCurrentThread: Boolean,
        background: Boolean = false,
    ): LsdScenario {
        val scenario = newScenario.create(key, reportKey, sequence.incrementAndGet(), background)
        synchronized(lock) {
            check(!active.containsKey(key)) { "A scenario with key '$key' is already running" }
            // Not into an app mode request: what was captured while the app was idle (a scheduled job)
            // belongs to no request, and the default scenario's captures are left out of the app report.
            if (reportKey != AppMode.REPORT_KEY && active.isEmpty() && !defaultScenario.isEmpty()) scenario.addAll(defaultScenario.drain())
            active[key] = scenario
        }
        if (bindCurrentThread) bound.set(scenario)
        return scenario
    }

    fun current(): LsdScenario? = bound.get()?.takeIf { isActive(it) }

    fun find(key: String): LsdScenario? = active[key]

    fun findByCorrelationId(id: String): LsdScenario? = active.values.firstOrNull { it.correlationId == id }

    /**
     * The only running scenario; null when none or several are running. App mode's scenarios are not
     * counted: each is one request of a running application, not "the test that is running", so work
     * that belongs to no scenario (a scheduled job, a plain thread) must not be drawn into one.
     */
    fun onlyRunning(): LsdScenario? = runningOutsideAppMode().singleOrNull()

    /** The running scenarios that are not app mode's. */
    private fun runningOutsideAppMode(): List<LsdScenario> = active.values.filter { it.reportKey != AppMode.REPORT_KEY }

    fun isActive(scenario: LsdScenario): Boolean = isDefault(scenario) || active[scenario.key] === scenario

    fun isDefault(scenario: LsdScenario): Boolean = scenario === defaultScenario

    fun isEmpty(): Boolean = active.isEmpty()

    /** Running scenarios of [reportKey], in the order they began. */
    fun running(reportKey: String?): List<LsdScenario> = active.values.filter { it.reportKey == reportKey }.sortedBy { it.sequence }

    /** Take [scenario] out of the running set. False if it was not running (already completed). */
    fun remove(scenario: LsdScenario): Boolean = active.remove(scenario.key, scenario)

    /** Visible to report writing from the moment [scenario] leaves [active] until it is stored. */
    fun startCompleting(scenario: LsdScenario) {
        completing.add(scenario)
    }

    fun finishCompleting(scenario: LsdScenario) {
        completing.remove(scenario)
    }

    fun isCompleting(reportKey: String?): Boolean = completing.any { it.reportKey == reportKey }

    /** Unbind [scenario] from every thread that still points at it. */
    fun forget(scenario: LsdScenario) = bound.forget(scenario)

    fun bindThread(scenario: LsdScenario): LsdBinding = LsdBinding(bound.set(scenario))

    /** Order of a scenario completed from the default scenario, after every begun one so far. */
    fun nextOrder(): Long = sequence.incrementAndGet()

    /** Where an unscoped call goes: the bound scenario, the only running one, or the default. */
    fun target(): LsdScenario {
        current()?.let { return it }
        val running = runningOutsideAppMode()
        if (running.size == 1) return running.single()
        if (running.size > 1 && !warnedAmbiguous) {
            warnedAmbiguous = true
            CaptureLog.unattributed(running.size)
        }
        return defaultScenario
    }

    /** Abandon and forget every scenario. Call with [lock] held. */
    fun clear() {
        active.values.forEach { it.abandonCalls() }
        active.clear()
        completing.clear()
        defaultScenario.abandonCalls()
        defaultScenario.drain()
        warnedAmbiguous = false
    }

    /** Unbind the calling thread. */
    fun unbindCurrentThread() = bound.remove()
}

/** Makes a scenario for [ScenarioRegistry]: [LsdScenario]'s constructor, with its context bound. */
internal fun interface ScenarioFactory {
    fun create(
        key: String,
        reportKey: String?,
        sequence: Long,
        background: Boolean,
    ): LsdScenario
}
