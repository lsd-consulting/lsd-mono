package io.github.lsdconsulting.lsd.mono.jvm

/**
 * Where a capture made through the direct API goes in app mode when it belongs to no scenario: a
 * scheduled job, startup work, a plain thread, between requests (#225 follow-up). Such captures used
 * to pile up in the context's default scenario for the life of the app, unbounded.
 *
 * They go into a **background scenario** of the app run instead: an app-mode scenario titled
 * [TITLE], streamed to LSD Studio as it fills, and completed once [MAX_CAPTURES] captures have been
 * sent to it. The next capture then begins a new one. So at most one is filling, and each holds
 * at most that many captures. Completed ones are kept in the report like any other scenario, under
 * the report's 500-scenario cap, with its "earlier scenarios not kept" note. The one still running
 * when the report is written at exit is completed under [TITLE] as a success.
 *
 * A scenario that is full is **sealed**, not completed at once: a thread that chose it may still be
 * adding its event, and a completed scenario refuses events. It is completed when the last of those
 * threads is done, and anything that arrives for it after it was sealed (a late reply to a call it
 * holds, say) goes to the scenario now filling. [adding] is how a capture is added, so none is lost.
 *
 * At exit the report waits for the adders of background scenarios to finish, then completes those
 * scenarios as successes, so none is written as one that was left running. The wait is bounded by
 * [EXIT_WAIT_MILLIS]: if it runs out, a WARN is logged and the scenarios are completed anyway. No new
 * background scenario begins once the report is being written; a capture that comes after it goes to
 * the default scenario.
 *
 * Known limit: only a thread that is inside [adding] counts as an adder. A thread that has picked a
 * background scenario (through [target]) but has not started adding to it is not waited for at exit,
 * and neither is a `lsd.capture { }` block, which picks its scenario when the block starts and adds
 * its events when it ends. If the report is written first, such a capture is dropped with the
 * late-capture message. Counting from [target] would let exit wait on user code inside the block.
 *
 * The background scenario is never bound to a thread and is never "the only running scenario":
 * it is one of app mode's scenarios, which [ScenarioRegistry] does not count for that.
 */
internal class IdleCaptures(
    private val app: AppMode,
    private val lock: Any,
    private val host: Host,
) {
    /**
     * What background scenarios need of the run that holds them: a narrow view, so this class does not
     * depend on [LsdContext] (see [AppRun]).
     */
    interface Host {
        /** A new background scenario, begun and admitted into the run; null when the run is closing. */
        fun begin(): LsdScenario?

        /** Whether [scenario] is still running. */
        fun isActive(scenario: LsdScenario): Boolean

        /** Complete [scenario] under [TITLE] as a success. */
        fun complete(scenario: LsdScenario)

        /** Called with [lock] held when a background scenario has no adder any more. */
        fun released()
    }

    private var current: LsdScenario? = null
    private var captures = 0

    /** The sealed scenarios, which wait for their adders to finish; and how many adders each has. Both guarded by [lock]. */
    private val sealed = HashSet<LsdScenario>()
    private val adders = HashMap<LsdScenario, Int>()

    /** The app report is being, or has been, written: no new background scenario, and none completed by its last adder. */
    private var exiting = false

    /**
     * The background scenario for a capture that belongs to no scenario, or null to use the default
     * scenario: app mode is off, or the run is closing (a new scenario is then refused). Called for
     * each such capture, so the scenario is only begun once there is something to put in it.
     */
    fun target(): LsdScenario? =
        synchronized(lock) {
            if (!app.active() || exiting) return null
            val filling = current?.takeIf { host.isActive(it) && it !in sealed }
            val scenario = if (filling == null || captures >= MAX_CAPTURES) next(filling) ?: return null else filling
            captures++
            scenario
        }

    /** A fresh background scenario, and [full] sealed; null if the run is closing. */
    private fun next(full: LsdScenario?): LsdScenario? {
        val scenario = host.begin() ?: return null
        current = scenario
        captures = 0
        full?.let(::seal)
        return scenario
    }

    /**
     * Whether [scenario] is a background scenario, whose adds go through [adding]. Told by the flag it was
     * begun with, not by its key, so a scenario whose key merely looks like one is not taken for one.
     */
    fun owns(scenario: LsdScenario): Boolean = scenario.background

    /**
     * Runs [add] with the scenario a capture for background scenario [scenario] belongs in, and
     * holds that scenario open until it returns: [scenario] itself, or, if it is full (sealed, or
     * already completed because it had no adders when a thread that chose it before it filled got
     * here), the one now filling. Returns what [add] did.
     */
    fun adding(
        scenario: LsdScenario,
        add: (LsdScenario) -> Boolean,
    ): Boolean {
        val into =
            synchronized(lock) {
                val gone = scenario in sealed || !host.isActive(scenario)
                // Sealed or complete: the scenario now filling. At exit there is none, and the capture
                // stays in [scenario], which is kept open until its adders are done.
                val filling = if (gone && !exiting) target()?.takeIf { it !== scenario } else null
                (filling ?: scenario).also { adders.merge(it, 1, Int::plus) }
            }
        try {
            return add(into)
        } finally {
            synchronized(lock) { release(into) }
        }
    }

    private fun release(scenario: LsdScenario) {
        val left = adders.merge(scenario, -1, Int::plus) ?: return
        if (left > 0) return
        adders.remove(scenario)
        if (!exiting && sealed.remove(scenario)) complete(scenario)
        host.released()
    }

    private fun seal(full: LsdScenario) {
        if (adders.containsKey(full)) sealed.add(full) else complete(full)
    }

    private fun complete(scenario: LsdScenario) = host.complete(scenario)

    /**
     * The app report is about to be written: no new background scenario from now on, and those that
     * have no adder are completed, so they are completed under [TITLE] as a success and not as
     * scenarios that were left running. [awaitAdders] waits for the others.
     */
    fun finish() {
        synchronized(lock) {
            exiting = true
            val filling = current?.takeIf { host.isActive(it) }?.takeIf { it !in sealed }
            current = null
            filling?.let(::seal)
            // A sealed scenario with no adder was completed when it was sealed; one with adders is
            // left to awaitAdders, which completes it once its adders are done.
            sealed.filter { !adders.containsKey(it) }.forEach {
                sealed.remove(it)
                complete(it)
            }
        }
    }

    /** Whether a background scenario still has an adder, which may be about to add to it. */
    fun hasAdders(): Boolean = synchronized(lock) { adders.keys.any { it in sealed || (owns(it) && host.isActive(it)) } }

    /** Complete the background scenarios that were waiting for their adders, which are done now. */
    fun completeSealed() {
        synchronized(lock) {
            sealed.toList().forEach { complete(it) }
            sealed.clear()
        }
    }

    /** Forget the run, as [LsdContext.clear] does: a new one can begin background scenarios. */
    fun reset() {
        synchronized(lock) {
            exiting = false
            current = null
            captures = 0
            sealed.clear()
            adders.clear()
        }
    }

    companion object {
        /** The title of every background scenario. */
        const val TITLE = "Background work"

        /** How many captures one background scenario takes before the next is begun. */
        const val MAX_CAPTURES = 200

        /** How long the app report waits at exit for captures still being added to a background scenario. */
        const val EXIT_WAIT_MILLIS = 5_000L

        /** How a background scenario's key begins, for logs; [owns] goes by [LsdScenario.background]. */
        const val KEY_PREFIX = "lsd-app-mode-background-"
    }
}
