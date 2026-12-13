package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Scenario

/**
 * Something that follows scenarios as an [LsdContext] runs them, apart from the report file:
 * LSD Studio's live capture is one. The context tells each of its listeners about every step of a
 * scenario's life, so a new output (a trace exporter, say) is a new listener, not a change to the
 * context.
 *
 * Every method does nothing unless overridden. A listener must not fail or hold up a capture: the
 * context calls each one on the capturing thread, and one that throws is warned about once and
 * skipped for that call, so the others still hear of it and the test goes on.
 *
 * Some calls, such as those for a background scenario in app mode, are made while the context holds
 * its report lock (which is reentrant). A listener must not block, must not wait on another thread
 * that captures, and must not call back into the context: any of these can stall every capture, or
 * deadlock. A callback that captures into the context calls the listeners again, and a loop of
 * that ends in a [StackOverflowError].
 *
 * [reportKey] is the key a scenario was begun with, as [LsdScenario.reportKey] has it: it names the
 * report the scenario belongs to, and null names the default one.
 */
internal interface ScenarioListener {
    /** The title [reportKey]'s report will be written with, given before its first scenario begins. */
    fun title(
        reportKey: String?,
        title: String,
    ) {}

    /** A scenario of [reportKey]'s report began. */
    fun begun(reportKey: String?) {}

    /**
     * [scenario] of [reportKey]'s report began, titled [title], and can be followed as it runs.
     * [snapshot] maps what it has captured so far as its report would, titled as given, or null once it has completed.
     */
    fun started(
        reportKey: String?,
        scenario: Any,
        title: String,
        snapshot: (title: String) -> Scenario?,
    ) {}

    /** [scenario] captured more. */
    fun captured(scenario: Any) {}

    /** [scenario] of [reportKey]'s report completed, as [stored]. [scenario] is null when a completed scenario is reported without its running form. */
    fun completed(
        reportKey: String?,
        stored: Scenario,
        scenario: Any? = null,
    ) {}

    /** [scenario] was discarded: it is not in the report file. */
    fun discarded(scenario: Any) {}

    /** [reportKey]'s report was written (or, in app mode, found to have nothing to write). */
    fun written(reportKey: String?) {}

    /** Whether the app run has a report open changed, or the context was cleared: a listener that keeps the JVM's shutdown hook should match it to what it still needs. */
    fun syncExitHook() {}

    /** Whether a JVM shutdown hook of this listener is registered, for tests. */
    val exitHookRegistered: Boolean get() = false
}
