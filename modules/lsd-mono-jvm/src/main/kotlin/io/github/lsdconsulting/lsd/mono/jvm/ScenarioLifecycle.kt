package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Scenario
import io.github.lsdconsulting.lsd.mono.jvm.domain.ScenarioError
import io.github.lsdconsulting.lsd.mono.jvm.domain.Status
import io.github.lsdconsulting.lsd.mono.jvm.domain.orderAndAnalyse

/**
 * How a scenario of one [LsdContext] begins, is streamed, and ends: completed into [reports] or
 * discarded, by its test or, when its report is written first, as one still running.
 *
 * **Locking:** a scenario leaves the running set and enters the completing set under the report
 * [lock], in one step, and is stored in [reports] and leaves the completing set under it again, with
 * a [ReportLock.signal]. Between the two it is analysed with the lock released. So report writing,
 * which takes the lock and [awaitCompletionsLocked] before it takes a report's scenarios, never misses
 * a scenario that is being completed.
 */
internal class ScenarioLifecycle(
    private val lock: ReportLock,
    private val scenarios: ScenarioRegistry,
    private val reports: CompletedReports,
    private val participants: ScenarioParticipants,
    private val listeners: ScenarioListeners,
    private val timingConfig: TimingConfig,
) {
    private val defaultScenario get() = scenarios.defaultScenario

    /**
     * Runs in [complete] between its two locked steps, after the scenario has left the running set and
     * before it is stored; tests use it to hold that window open.
     */
    @Volatile
    internal var afterLeavingRunning: () -> Unit = {}

    /** Begin a scenario, as [LsdContext.beginScenario] does, and tell the listeners. */
    fun begin(
        reportKey: String?,
        key: String,
        bindCurrentThread: Boolean,
    ): LsdScenario = scenarios.begin(reportKey, key, bindCurrentThread).also { listeners.broadcast { it.begun(reportKey) } }

    /** Stream [scenario] under [title] while it runs; not the default scenario, nor one that has ended. */
    fun stream(
        scenario: LsdScenario,
        title: String,
    ) {
        if (scenario === defaultScenario || !scenarios.isActive(scenario)) return
        listeners.broadcast { it.started(scenario.reportKey, scenario, title) { titled -> soFar(scenario, titled) } }
    }

    /** [scenario] as its report would have it if it completed now, titled [title]; null once it has. */
    private fun soFar(
        scenario: LsdScenario,
        title: String,
    ): Scenario? {
        val captured = scenario.captured() ?: return null
        val (events, timing) = orderAndAnalyse(captured, timingConfig.effectiveOrderByStartedAt())
        return Scenario(title = title, participants = participants.usedBy(scenario, events), events = events, timing = timing)
    }

    /**
     * Complete [scenario] and keep it for its report. The default scenario is drained and stays open;
     * any other is closed, and a second completion does nothing.
     */
    fun complete(
        scenario: LsdScenario,
        title: String,
        description: String?,
        status: Status,
        error: ScenarioError?,
    ) {
        val (facts, captured) =
            if (scenario === defaultScenario) {
                defaultScenario.drain()
            } else {
                // Leave the running set and enter the in-flight set under the same lock as
                // reports.add / reports.take, so a concurrent report write cannot miss it.
                synchronized(lock) {
                    if (!scenarios.remove(scenario)) return
                    scenarios.startCompleting(scenario)
                }
                scenario.close().also { afterLeavingRunning() }
            }
        scenarios.forget(scenario)
        CaptureLog.unreplied(title, scenario.abandonCalls())
        val (events, timing) = orderAndAnalyse(captured, timingConfig.effectiveOrderByStartedAt())
        val stored =
            synchronized(lock) {
                val stored =
                    Scenario(
                        title = title,
                        description = description.orEmpty(),
                        status = status,
                        facts = facts,
                        participants = participants.usedBy(scenario, events),
                        events = events,
                        error = error,
                        timing = timing,
                    )
                val order = if (scenario === defaultScenario) scenarios.nextOrder() else scenario.sequence
                reports.add(scenario.reportKey, order, stored, background = scenario.background)
                if (scenario !== defaultScenario) {
                    scenarios.finishCompleting(scenario)
                    lock.signal()
                }
                stored
            }
        listeners.broadcast { it.completed(scenario.reportKey, stored, scenario) }
    }

    /** Stop capturing into [scenario] without keeping it. The default scenario is drained and stays open. */
    fun discard(scenario: LsdScenario) {
        scenario.abandonCalls()
        if (scenario === defaultScenario) {
            defaultScenario.drain()
            return
        }
        if (scenarios.remove(scenario)) scenario.close()
        scenarios.forget(scenario)
        listeners.broadcast { it.discarded(scenario) }
    }

    /** Take away a scenario that was registered but never admitted, so it never reached a listener. */
    fun discardUnopened(scenario: LsdScenario) {
        if (scenarios.remove(scenario)) scenario.close()
        scenarios.forget(scenario)
    }

    /**
     * Scenarios for [reportKey] that are still running (those [include] picks) are completed now, as
     * [Status.WARN] with [LsdContext.NOT_COMPLETED_NOTE] as their description and [titleOf] or their key
     * as their title, so they appear in the report and stop attracting captures. A scenario completed
     * concurrently by its test keeps that completion.
     */
    fun completeStillRunning(
        report: String,
        reportKey: String?,
        titleOf: (LsdScenario) -> String? = { null },
        include: (LsdScenario) -> Boolean = { true },
    ) {
        val running = scenarios.running(reportKey).filter(include)
        if (running.isEmpty()) return
        CaptureLog.stillRunning(report, running)
        running.forEach { complete(it, titleOf(it) ?: it.key, LsdContext.NOT_COMPLETED_NOTE, Status.WARN, null) }
    }

    /**
     * A scenario that has left the running set but is still being analysed is invisible to
     * [completeStillRunning] and not yet in [reports]. Call with [lock] held: it is released while the
     * completing thread analyses the scenario.
     */
    fun awaitCompletionsLocked(reportKey: String?) {
        lock.awaitWhile("in-flight scenario completions") { scenarios.isCompleting(reportKey) }
    }

    /** Drop what the default scenario holds, saying so when there was anything, for a report titled [report]. */
    fun dropStrayCaptures(report: String) {
        defaultScenario.abandonCalls()
        val (facts, events) = defaultScenario.drain()
        if (facts.isNotEmpty() || events.isNotEmpty()) CaptureLog.strayCaptures(report, events.size, facts.size)
    }
}
