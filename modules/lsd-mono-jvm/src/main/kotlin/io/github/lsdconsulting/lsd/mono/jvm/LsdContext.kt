package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Message
import io.github.lsdconsulting.lsd.mono.jvm.domain.Participant
import io.github.lsdconsulting.lsd.mono.jvm.domain.ScenarioError
import io.github.lsdconsulting.lsd.mono.jvm.domain.SequenceEvent
import io.github.lsdconsulting.lsd.mono.jvm.domain.Status
import io.github.lsdconsulting.lsd.mono.jvm.live.LiveCapture
import io.github.lsdconsulting.lsd.mono.jvm.live.LiveFrames
import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties
import io.github.lsdconsulting.lsd.mono.jvm.report.HtmlReportSink
import io.github.lsdconsulting.lsd.mono.jvm.report.ReportJsonMapper
import io.github.lsdconsulting.lsd.mono.jvm.report.ReportSink
import io.github.lsdconsulting.lsd.mono.report.model.KnownReportSource
import io.github.lsdconsulting.lsd.mono.report.model.ReportJson
import java.io.File
import java.net.URI
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.Callable
import java.util.function.Consumer

/**
 * Capture + report façade inspired by legacy `com.lsd.core.LsdContext`.
 *
 * **Mirrored:** participants, facts, `capture` of messages / responses / notes
 * (over / left / right) / delays / spacers / short arrows / logical dividers /
 * lifelines, scenario completion, report + index writers.
 * Completing a report serialises [ReportJson] (the report shape) and injects
 * it into the interactive SVG shell.
 *
 * **Sections** (`section`) replace PlantUML `newpage`: they stay in the same
 * event stream and do not drop lifeline activations.
 *
 * **Metrics:** message count and captured duration (each call's `took` or `Timing`
 * duration, else call-to-reply time, counted once). Slow calls show in the Timing view. Gated by [ReportOptions.metricsEnabled] (default on).
 * Labels in the shell truncate to [ReportOptions.labelMaxWidth].
 *
 * **Activate colour:** optional on [activate]; omitted from JSON when absent.
 * **Timing:** see `domain/EventTiming.kt`. [completeScenario] pairs calls and replies, works out
 * each scenario's accuracy and applies clock ordering ([TimingConfig.orderByStartedAt]) before the scenario
 * is stored, so layout and JSON see the same order.
 *
 * **Threads:** every method is thread-safe. Each running scenario has its own
 * buffer ([LsdScenario]). A thread that called [beginScenario] captures into that
 * scenario. A thread that is not bound captures into the only running scenario, or
 * into the default scenario when there are none, which is how single-threaded code
 * has always worked. With several scenarios running, an unbound capture cannot be
 * attributed: it goes to the default scenario and a warning is logged once. Use
 * [LsdScenario.bind] or [wrap] to carry a scenario onto other threads.
 *
 * **Reports:** scenarios are grouped by [LsdScenario.reportKey], so parallel test
 * classes or features each get their own report from [completeReport].
 *
 * **Getting one:** [LsdContext.instance] (`LsdContext.getInstance()` from Java).
 *
 * **Deferred:** legacy include-files.
 */
public class LsdContext internal constructor(scenarioListeners: List<ScenarioListener>, sink: ReportSink) :
    Capturer(),
    InteractionSink {
        /** A context wired as the JVM's one is: LSD Studio's live capture listening, and the HTML report as the sink. */
        internal constructor() : this(Late())

        /** Gives the default listeners the context they are built before: set once, by the constructor that makes them. */
        private class Late {
            @Volatile
            lateinit var context: LsdContext
        }

        private constructor(late: Late) : this(defaultListeners(late), HtmlReportSink()) {
            late.context = this
        }

        /** Timing settings for scenarios completed from now on; change them with [configure]. */
        public val timingConfig: TimingConfig = TimingConfig()

        /**
         * Change [timingConfig], from Kotlin or Java alike, and return this context:
         * `lsd.configure { it.orderByStartedAt(ClockOrdering.ALL_SOURCES) }` or
         * `lsd.configure(t -> t.orderByStartedAt(ClockOrdering.OFF))`.
         */
        public fun configure(settings: Consumer<TimingConfig>): LsdContext = apply { settings.accept(timingConfig) }

        /** Same as [ingest]. */
        override fun accept(interaction: Interaction): Unit = ingest(interaction)

        @Volatile
        internal var idGenerator = IdGenerator(LsdProperties.deterministicIds())
            private set

        /**
         * Copies message data when it is captured (see [PayloadConverters]). Register
         * converters and redaction rules here; limits and the built-in redaction come from
         * `lsd.mono.payload.*` and are re-read by [clear].
         */
        public val payloads: PayloadConverters = PayloadConverters()

        /** Re-read on each access so tests can point a long-lived instance at a TempDir. */
        internal val outputDirectory: File
            get() = File(LsdProperties.outputDirectory())

        // The collaborators below share report-level state, and all of it is guarded by [lock]. They are
        // made in the order they need each other; none of them knows this context, only what it is given.

        /** Guards report-level state: participants, scenarios and completed reports. Reentrant, as `synchronized` is. */
        private val lock = ReportLock()
        private val guard = CaptureGuard()
        private val listeners = ScenarioListeners(scenarioListeners, guard)

        /** App mode: whether it is on, and what is particular to its one report. */
        private val app = AppMode()
        private val reports = CompletedReports(lock, limit = { key -> if (key == AppMode.REPORT_KEY) app.maxScenarios else Int.MAX_VALUE })
        private val participants = ScenarioParticipants(lock, isDefault = { scenarios.isDefault(it) })
        private val scenarios =
            ScenarioRegistry(lock) { key, reportKey, sequence, background -> LsdScenario(this, key, reportKey, sequence, background) }
        private val lifecycle = ScenarioLifecycle(lock, scenarios, reports, participants, listeners, timingConfig)
        private val assembler =
            ReportAssembler(
                lock,
                scenarios,
                reports,
                lifecycle,
                app,
                listeners,
                sink,
                ReportJsonMapper { idGenerator.next() },
                outputDirectory = { outputDirectory.toPath() },
            )
        private val appRun = AppRun(app, lock, scenarios, lifecycle, assembler, listeners, guard)
        private val binder = EventBinder { idGenerator }
        private val openReport = ThreadLocal<LsdReport>()

        /** App mode's background scenarios (see [IdleCaptures]). */
        internal val idle: IdleCaptures get() = appRun.idle

        /** Whether the JVM's shutdown hook is registered for live capture or an app mode report, for tests. */
        internal val exitHookRegistered: Boolean get() = listeners.exitHookRegistered

        /** How many scenarios an app mode report keeps; tests lower it. */
        internal var appMaxScenarios: Int
            get() = app.maxScenarios
            set(value) {
                app.maxScenarios = value
            }

        /** How long the app report waits at exit for captures still being added to a background scenario. */
        internal var idleExitWaitMillis: Long
            get() = appRun.idleExitWaitMillis
            set(value) {
                appRun.idleExitWaitMillis = value
            }

        /** Whether the app run has a report open, which keeps the JVM's shutdown hook. */
        internal val appReportOpen: Boolean get() = appRun.reportOpen

        private val defaultScenario get() = scenarios.defaultScenario

        /**
         * Declare participants, to give them a type (shape), display name or colour, and to fix
         * their order on the diagram. Events refer to them by name, id or display name. A
         * participant that is never declared is drawn as a plain [ParticipantType.PARTICIPANT]
         * the first time an event names it. Declaring an id twice with a different name keeps both,
         * with a numbered id for the second.
         *
         * Declarations go where captures do. Inside a scenario (the bound one, or the only running
         * one), they apply to that scenario only, so tests running in parallel can't change each
         * other's participants. Made with no scenario running (for example in a `@BeforeAll`), they
         * apply to every scenario, and a scenario's own declaration of the same id takes precedence.
         */
        public fun addParticipants(vararg additional: Participant): Unit = addParticipants(additional.toList())

        /** [addParticipants] for a list. */
        public fun addParticipants(additional: List<Participant>) {
            // Where captures go, but declaring a participant is not a capture: it begins no background scenario.
            participants.declare(scenarios.target(), additional)
        }

        /**
         * Start a scenario and, by default, bind the calling thread to it.
         * Test integrations call this when a test starts. With no other scenario running,
         * it takes over anything captured unbound since the last scenario finished (for
         * example in a `@BeforeAll`), as single-threaded runs always did.
         *
         * @param reportKey groups scenarios into one report; pass the same key to [completeReport].
         * @param key unique among running scenarios; [findScenario] looks it up.
         */
        @JvmOverloads
        public fun beginScenario(
            reportKey: String? = null,
            key: String = UUID.randomUUID().toString(),
            bindCurrentThread: Boolean = true,
        ): LsdScenario = lifecycle.begin(reportKey, key, bindCurrentThread)

        /**
         * Begin a scenario for one unit of work in a running application (a request, say), or
         * return null when app mode is off ([LsdProperties.APP_MODE] with [LsdProperties.STUDIO_URL]
         * set). For integrations: this is the one hook they use, so each does not build its own.
         *
         * The scenario belongs to the run's one report, titled `lsd.mono.app.name` or after the
         * main class, and is streamed to LSD Studio as it runs, under [title]. It is not bound to
         * any thread: the integration binds it where the work runs ([LsdScenario.bind]) and
         * completes it with [LsdScenario.complete], under the same [title], when the work ends. The
         * report is written when the JVM exits, completing any scenario still running as
         * [Status.WARN]. It keeps only the last 500 scenarios, and says so when it drops older ones.
         */
        @InternalLsdApi
        public fun beginAppScenario(title: String): LsdScenario? = appRun.begin(title)

        /**
         * Writes the app mode report, as the JVM's shutdown hook does at exit (see [beginAppScenario]);
         * a no-op when nothing was captured or it was written already. From here on [beginAppScenario]
         * returns null, until [clear]. For tests (see the test fixture `AppRuns`).
         */
        internal fun finishAppReport(): Unit = appRun.finish()

        /**
         * The title [reportKey]'s report will be written with, given before its first scenario
         * begins, so a live capture to LSD Studio is titled from the start. For integrations.
         */
        @InternalLsdApi
        public fun reportTitle(
            reportKey: String?,
            title: String,
        ) {
            listeners.broadcast { it.title(reportKey, title) }
        }

        /**
         * The title [scenario] will be completed with, given when it begins, so a live capture to
         * LSD Studio can show it, and each of its events, while it runs. For integrations.
         */
        @InternalLsdApi
        public fun scenarioTitle(
            scenario: LsdScenario,
            title: String,
        ): Unit = lifecycle.stream(scenario, title)

        /**
         * The scenario the calling thread is bound to, if it is still running. That is the one
         * bound on this thread, or else one inherited from the thread that started it (see
         * [LsdScenario.bind] and the README on threads; pool workers do not inherit).
         */
        public fun currentScenario(): LsdScenario? = scenarios.current()

        /** A running scenario by the key it was begun with. */
        public fun findScenario(key: String): LsdScenario? = scenarios.find(key)

        /**
         * The value to send in the [LsdHeaders.SCENARIO] header on a request or message to [host]:
         * the current scenario's opaque [LsdScenario.correlationId], or null (send no header) when
         * no scenario is current or [host] is not allowed. Allowed hosts come from
         * `lsd.mono.propagation.allowedHosts`, by default only loopback (`localhost`,
         * `127.0.0.1`, `::1`), so a client interceptor never tags calls to third parties.
         */
        public fun scenarioHeaderValue(host: String): String? =
            guarded("scenario header", { null }) {
                if (!HostAllowList.fromProperties().allows(host)) return@guarded null
                currentScenario()?.correlationId
            }

        /** [scenarioHeaderValue] for the host of [uri]; null when it has none. */
        public fun scenarioHeaderValue(uri: URI): String? = guarded("scenario header", { null }) { uri.host?.let(::scenarioHeaderValue) }

        /**
         * The running scenario whose [LsdScenario.correlationId] is [headerValue], as received in
         * the [LsdHeaders.SCENARIO] header; null when none is running (or the value is null).
         */
        public fun findScenarioByHeader(headerValue: String?): LsdScenario? =
            guarded("scenario header lookup", { null }) {
                val wanted = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return@guarded null
                scenarios.findByCorrelationId(wanted)
            }

        /**
         * The scenario a capture on the calling thread belongs to, for an integration that captures
         * on threads it does not start (an HTTP server's request threads, say) and needs the
         * scenario itself rather than an unscoped capture: the [currentScenario], else the only
         * running scenario. Null when no scenario is current and none, or several, are running, so
         * the caller can leave the event out rather than guess.
         */
        @InternalLsdApi
        public fun runningScenario(): LsdScenario? = guarded("running scenario", { null }) { currentScenario() ?: scenarios.onlyRunning() }

        /**
         * Wrap [task] so it runs bound to the calling thread's current scenario, for
         * handing work to an executor. Returns [task] unchanged when there is none.
         */
        public fun wrap(task: Runnable): Runnable = currentScenario()?.wrap(task) ?: task

        /** [wrap] for a task that returns a value. */
        public fun <T> wrap(task: Callable<T>): Callable<T> = currentScenario()?.wrap(task) ?: task

        /**
         * Run [block] as a scenario called [title], bound to the calling thread, and complete it
         * when the block ends: as [Status.SUCCESS], or, if the block throws, as [Status.ERROR]
         * with the exception as its [ScenarioError] before the exception is rethrown. The thread
         * gets back whatever scenario it was bound to before, so scenarios nest: an inner one
         * shadows the outer one until it ends. Scenarios on different threads are independent.
         *
         * ```kotlin
         * lsd.scenario("Place an order", description = "Given … When … Then …") {
         *     addFact("orderId", "ord-1001")
         *     capture { "Customer" calls "Web Shop" label "click Place order" }
         *     placeOrder()        // interceptors on this thread capture into this scenario
         * }
         * ```
         *
         * @param reportKey the report to add it to. By default, the [report] block running on
         * this thread, or else the default report.
         * @return what [block] returned.
         */
        @OptIn(InternalLsdApi::class)
        @JvmSynthetic
        public fun <T> scenario(
            title: String,
            description: String? = null,
            reportKey: String? = null,
            block: LsdScenario.() -> T,
        ): T {
            val scenario = beginScenario(reportKey ?: openReport.get()?.key, bindCurrentThread = false)
            lifecycle.stream(scenario, title)
            return scenario.bind().use {
                val result =
                    try {
                        scenario.block()
                    } catch (e: Throwable) {
                        scenario.complete(title, description, Status.ERROR, scenarioError("Failed", e))
                        throw e
                    }
                scenario.complete(title, description)
                result
            }
        }

        /**
         * The error for a scenario that failed with [cause], as the integrations make it: its stack trace is
         * left out when `lsd.mono.hideStacktrace` ([LsdProperties.HIDE_STACKTRACE]) is true. For integrations;
         * [ScenarioError.of] takes the setting as an argument and does not read the property.
         */
        @InternalLsdApi
        public fun scenarioError(
            headline: String,
            cause: Throwable?,
        ): ScenarioError = ScenarioError.of(headline, cause, LsdProperties.hideStacktrace())

        /** Java form of [scenario]: `lsd.scenario("Place an order", s -> s.addFact("orderId", "ord-1001"))`. */
        @JvmOverloads
        public fun scenario(
            title: String,
            description: String? = null,
            reportKey: String? = null,
            block: Consumer<LsdScenario>,
        ): Unit = scenario(title, description, reportKey) { block.accept(this) }

        /**
         * Java form of [scenario] for a block that returns a value: `int n = lsd.scenario("Count", () -> count())`.
         * Capture through `lsd`, which is bound to the scenario inside the block.
         * It is a [Callable] rather than a `Function<LsdScenario, T>` because javac cannot choose
         * between `Consumer` and `Function` for a lambda such as `s -> s.addFact("k", "v")`.
         */
        @JvmOverloads
        public fun <T> scenario(
            title: String,
            description: String? = null,
            reportKey: String? = null,
            block: Callable<T>,
        ): T = scenario(title, description, reportKey) { block.call() }

        /**
         * Run [block] as one report called [title], then write it with [completeReport] and
         * update the index with [createIndex]. The report has its own key, so `report { }`
         * blocks on parallel threads never mix scenarios. A [scenario] in the block, or in
         * code it calls on this thread, goes into this report. The report is written even when
         * the block throws, and the exception is rethrown.
         *
         * ```kotlin
         * val files = LsdContext.instance.report("Online shop") {
         *     scenario("Place an order") { capture { "Customer" calls "Web Shop" label "click Place order" } }
         *     scenario("Card declined") { … }
         * }
         * ```
         *
         * @return the files written; open [ReportFiles.diagramHtml].
         */
        @JvmSynthetic
        public fun report(
            title: String,
            block: LsdReport.() -> Unit,
        ): ReportFiles {
            val report = LsdReport(this, title, assembler.open(title))
            val previous = openReport.get()
            openReport.set(report)
            val failure =
                try {
                    report.block()
                    null
                } catch (e: Throwable) {
                    e
                } finally {
                    if (previous == null) openReport.remove() else openReport.set(previous)
                }
            val path =
                try {
                    completeReport(title, report.key).also { createIndex() }
                } catch (e: Throwable) {
                    if (failure == null) throw e
                    failure.addSuppressed(e)
                    null
                } finally {
                    assembler.close(report.key)
                }
            if (failure != null) throw failure
            return checkNotNull(path)
        }

        /** Java form of [report]: `ReportFiles files = lsd.report("Online shop", r -> r.scenario("Place an order", s -> { … }));`. */
        public fun report(
            title: String,
            block: Consumer<LsdReport>,
        ): ReportFiles = report(title) { block.accept(this) }

        /**
         * @param error structured failure (message + stack). Prefer this over HTML overlay
         * markup in [description].
         */
        @JvmOverloads
        public fun completeScenario(
            title: String,
            description: String? = null,
            status: Status = Status.SUCCESS,
            error: ScenarioError? = null,
        ) {
            // Not a capture: with nothing running this completes the default scenario, not a background one.
            lifecycle.complete(scenarios.target(), title, description, status, error)
        }

        /**
         * Write the scenarios completed for [reportKey] (the default report when null)
         * and forget them. File names come from the title plus a short hash of
         * `reportKey ?: title`, so reports with the same title do not overwrite each other.
         *
         * @return the files written; open [ReportFiles.diagramHtml].
         */
        @JvmOverloads
        public fun completeReport(
            title: String,
            reportKey: String? = null,
        ): ReportFiles = checkNotNull(assembler.write(title, reportKey, KnownReportSource.API))

        /**
         * [completeReport] for a test integration: [source] (`junit` or `cucumber`) is recorded in the
         * report's options, and the usage ping counts it once when the report is opened.
         */
        @InternalLsdApi
        public fun completeReport(
            title: String,
            reportKey: String?,
            source: String,
        ): ReportFiles = checkNotNull(assembler.write(title, reportKey, source, title))

        /**
         * [completeReport] for a test integration whose file names come from [fileTitle] rather than
         * the [title] shown in the report, so a better title does not rename the files.
         */
        @InternalLsdApi
        public fun completeReport(
            title: String,
            reportKey: String?,
            source: String,
            fileTitle: String,
        ): ReportFiles = checkNotNull(assembler.write(title, reportKey, source, fileTitle))

        /**
         * Write `index.html` listing every report in the output directory, including
         * reports written by other test JVMs (Gradle forks) or modules sharing it.
         */
        public fun createIndex(): Path = assembler.createIndex()

        /**
         * Forget everything: participants, running and completed scenarios, the default scenario's
         * captures and the reports written so far (files on disk stay). Calls still waiting for a
         * reply are abandoned without a warning. Re-reads the properties (deterministic ids, payload
         * limits and redaction) and keeps the registered payload converters and redaction rules. For test isolation.
         */
        public fun clear() {
            synchronized(lock) {
                idGenerator = IdGenerator(LsdProperties.deterministicIds())
                binder.reset()
                payloads.limits = PayloadConverters.Limits.fromProperties()
                payloads.redaction = PayloadConverters.Redaction.fromProperties()
                reports.clear()
                participants.clear()
                scenarios.clear()
                lock.signal()
            }
            // The app run is forgotten too: a new one can begin, and the shutdown hook goes unless a stream still needs it.
            // Known window, older than the split: between releasing the lock and this reset, a background capture can begin
            // a background scenario of the old run, which the reset then forgets. Harmless, as clear() is for tests only.
            appRun.reset()
            listeners.broadcast { it.syncExitHook() }
            scenarios.unbindCurrentThread()
        }

        /**
         * Capture several events together, into the current scenario: the bound one, the only
         * running one, or the default. The scenario is picked once, when the block starts, and
         * the events are added together when it ends. See [CaptureBlock].
         */
        @JvmSynthetic
        public fun capture(block: CaptureBlock.() -> Unit): Unit = target().capture(block)

        /** Java form of [capture]: `lsd.capture(c -> { c.message("A", "B"); c.activate("B"); })`. */
        public fun capture(block: Consumer<CaptureBlock>): Unit = target().capture(block)

        /** Into the current scenario: the bound one, the only running one, or the default. */
        override fun emit(events: List<SequenceEvent>) {
            guarded("event", { }) { captureInto(target(), events) }
        }

        override fun fact(key: String, value: String) {
            guarded("fact", { }) { target().addFact(key, value) }
        }

        override fun startCall(request: Message): PendingCall =
            guarded("call", { PendingCall.detached(defaultScenario, request) }) { target().startCall(request) }

        internal fun isActive(scenario: LsdScenario): Boolean = scenarios.isActive(scenario)

        /**
         * Bind [events] and add them to [scenario] together. [dataCopied] is true when a
         * capture block already copied the message data, at the line that wrote it.
         */
        internal fun captureInto(
            scenario: LsdScenario,
            events: List<SequenceEvent>,
            dataCopied: Boolean = false,
        ) {
            if (events.isEmpty()) return
            guarded(if (events.size == 1) "event" else "batch of events", { }) {
                // A background scenario is held open while the event is added (see IdleCaptures).
                if (idle.owns(scenario)) {
                    idle.adding(scenario) { into -> addEvents(into, events, dataCopied) }
                } else {
                    addEvents(scenario, events, dataCopied)
                }
            }
        }

        private fun addEvents(
            scenario: LsdScenario,
            events: List<SequenceEvent>,
            dataCopied: Boolean,
        ): Boolean {
            val resolve = { ref: String -> participants.resolve(scenario, ref) }
            val bound = events.map { binder.bind(if (dataCopied) it else copyData(it), resolve) }
            val added = scenario.addEvents(bound)
            if (added) {
                listeners.broadcast { it.captured(scenario) }
            } else {
                val what = if (bound.size == 1) "event" else "batch of ${bound.size} events"
                CaptureLog.late(scenario, what)
            }
            return added
        }

        /**
         * Run [block], a capture an interceptor may make from inside the application under test, so
         * a failure in it is logged and [fallback] returned rather than thrown into the application (#49).
         * See [CaptureGuard.guarded].
         */
        internal fun <T> guarded(
            kind: String,
            fallback: () -> T,
            block: () -> T,
        ): T = guard.guarded(kind, fallback, block)

        /** Copy a message's data now, so later changes by the caller do not reach the report (#27). */
        internal fun copyData(event: SequenceEvent): SequenceEvent =
            if (event is Message && event.data != null) event.copy(data = payloads.snapshot(event.data)) else event

        internal fun bindThread(scenario: LsdScenario): LsdBinding = scenarios.bindThread(scenario)

        internal fun complete(
            scenario: LsdScenario,
            title: String,
            description: String?,
            status: Status,
            error: ScenarioError?,
        ): Unit = lifecycle.complete(scenario, title, description, status, error)

        internal fun discard(scenario: LsdScenario): Unit = lifecycle.discard(scenario)

        /** See [ScenarioLifecycle.afterLeavingRunning]. */
        internal fun afterLeavingRunning(hook: () -> Unit) {
            lifecycle.afterLeavingRunning = hook
        }

        /** Waits for the scenarios of [reportKey] that are being completed, as writing its report does. For tests. */
        internal fun awaitCompletions(reportKey: String?) {
            synchronized(lock) { lifecycle.awaitCompletionsLocked(reportKey) }
        }

        /** Where an unscoped call goes: the bound scenario, the only running one, or the default. */
        private fun target(): LsdScenario {
            val target = scenarios.target()
            // In app mode, a capture that belongs to no scenario goes into a bounded background scenario
            // of the app run, not into the default scenario, which nothing drains any more.
            if (target === defaultScenario) return idle.target() ?: target
            return target
        }

        internal fun newParticipantRegistry(): ParticipantRegistry = participants.newRegistry()

        /** Holds [instance]. */
        public companion object {
            internal const val NOT_COMPLETED_NOTE: String =
                "Scenario was not completed before the report was written. Its events up to that point are shown."

            /**
             * The shared context that the JUnit and Cucumber integrations use, and that
             * interceptors and the top-level `lsd { }` capture into. It is the only context: the
             * constructor is internal, so lsd-mono's own tests can make isolated ones.
             */
            @JvmStatic
            public val instance: LsdContext = LsdContext()

            /**
             * The listeners the JVM's context has: LSD Studio's live capture, which needs the context it listens to
             * for its ids, whether the app run has a report open, and writing that report at exit.
             */
            private fun defaultListeners(late: Late): List<ScenarioListener> =
                listOf(
                    LiveCapture(
                        LiveFrames(ReportJsonMapper { late.context.idGenerator.next() }),
                        url = LsdProperties::studioUrl,
                        exitWanted = { late.context.appReportOpen },
                        beforeExit = { late.context.finishAppReport() },
                    ),
                )
        }
    }
