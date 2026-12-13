package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Status
import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties
import io.github.lsdconsulting.lsd.mono.report.model.KnownReportSource
import java.util.UUID

/**
 * App mode's run (#225) for one [LsdContext]: admits its scenarios (each request's, and the
 * background scenarios of [idle]) into the run's one report, and writes that report at exit.
 *
 * **Locking:** at exit, [finish] waits under the report [lock], for at most [idleExitWaitMillis], for
 * the adders of background scenarios; [IdleCaptures] signals the lock when a background scenario has no
 * adder left. The background scenarios are then completed under the same lock, before the report is
 * written.
 */
internal class AppRun(
    private val app: AppMode,
    private val lock: ReportLock,
    private val scenarios: ScenarioRegistry,
    private val lifecycle: ScenarioLifecycle,
    private val assembler: ReportAssembler,
    private val listeners: ScenarioListeners,
    private val guard: CaptureGuard,
    private val studioUrl: () -> String? = LsdProperties::studioUrl,
) {
    /** What [IdleCaptures] needs of the run, and nothing more. */
    private val host =
        object : IdleCaptures.Host {
            override fun begin(): LsdScenario? = beginBackground()

            override fun isActive(scenario: LsdScenario): Boolean = scenarios.isActive(scenario)

            override fun complete(scenario: LsdScenario) = lifecycle.complete(scenario, IdleCaptures.TITLE, null, Status.SUCCESS, null)

            override fun released() = lock.signal()
        }

    /** Where captures that belong to no scenario go while the app runs. */
    val idle: IdleCaptures = IdleCaptures(app, lock, host)

    /** How long the report waits at exit for captures still being added to a background scenario. */
    @Volatile
    var idleExitWaitMillis: Long = IdleCaptures.EXIT_WAIT_MILLIS

    /** Whether the run has a report open, which keeps the JVM's shutdown hook. */
    val reportOpen: Boolean get() = app.reportOpen

    /** A scenario for one unit of work, titled [title]; null when app mode is off or the run is closing. */
    fun begin(title: String): LsdScenario? {
        if (!app.active()) return null
        return guard.guarded("app scenario", { null }) { admit(UUID.randomUUID().toString(), title, background = false) }
    }

    /** A background scenario for [idle], titled [IdleCaptures.TITLE]; null when the run is closing. */
    private fun beginBackground(): LsdScenario? =
        guard.guarded("background scenario", { null }) {
            admit(IdleCaptures.KEY_PREFIX + UUID.randomUUID(), IdleCaptures.TITLE, background = true)
        }

    /**
     * Register a scenario of the run's report, admit it into the run, and stream it under [title]; null,
     * with the scenario discarded unopened, when the run is closing.
     */
    private fun admit(
        key: String,
        title: String,
        background: Boolean,
    ): LsdScenario? {
        // Registered before the closing check. If the run starts closing in between, the exit report leaves this
        // scenario out (it has no app title yet) and it is discarded unopened just below.
        val scenario = scenarios.begin(AppMode.REPORT_KEY, key, bindCurrentThread = false, background = background)
        if (!app.begun(scenario, title)) {
            lifecycle.discardUnopened(scenario)
            return null
        }
        val report = app.reportTitle()
        app.announce(report, studioUrl())
        listeners.broadcast { it.title(AppMode.REPORT_KEY, report) }
        lifecycle.stream(scenario, title)
        return scenario
    }

    /**
     * Write the run's report, as the JVM's shutdown hook does at exit; a no-op when nothing was captured
     * or it was written already. From here on [begin] returns null, until [reset].
     */
    fun finish() {
        if (!app.startClosing()) return
        try {
            idle.finish()
            // A background scenario with an adder is kept open for it, and completed once it is done.
            synchronized(lock) {
                if (!lock.awaitWhile(idleExitWaitMillis, "captures to a background scenario") { idle.hasAdders() }) {
                    // An adder that does not return must not keep the JVM from exiting.
                    CaptureLog.idleExitWaitExpired(idleExitWaitMillis)
                }
                idle.completeSealed()
            }
            // A scenario that was registered but not yet admitted by app.begun (it raced the exit) is not the run's:
            // it is left out, and its begin discards it.
            val written =
                assembler.write(
                    app.reportTitle(),
                    AppMode.REPORT_KEY,
                    KnownReportSource.API,
                    stillRunningTitle = app::titleOf,
                    stillRunningInclude = { app.titleOf(it) != null },
                )
            if (written != null) {
                assembler.createIndex()
            } else {
                // Nothing to write, but the run's Studio stream is finished all the same.
                listeners.broadcast { it.written(AppMode.REPORT_KEY) }
            }
        } finally {
            app.written()
            listeners.broadcast { it.syncExitHook() }
        }
    }

    /** Forget the run, as [LsdContext.clear] does: a new one can begin. */
    fun reset() {
        app.reset()
        idle.reset()
    }
}
