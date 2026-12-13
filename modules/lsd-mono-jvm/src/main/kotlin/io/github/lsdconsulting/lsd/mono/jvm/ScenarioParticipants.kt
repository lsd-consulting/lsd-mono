package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Participant
import io.github.lsdconsulting.lsd.mono.jvm.domain.SequenceEvent
import java.util.concurrent.atomic.AtomicLong

/**
 * Who takes part in the scenarios of one [LsdContext]: the participants declared outside any scenario,
 * which every scenario sees, and each scenario's own (#61). The default scenario, for captures that
 * belong to no scenario, uses the shared ones. Every read and change takes the report [lock], so a
 * participant first named on one thread has one id on all of them.
 */
internal class ScenarioParticipants(
    private val lock: ReportLock,
    /** Whether a scenario is the context's default scenario, which has no registry of its own. */
    private val isDefault: (LsdScenario) -> Boolean,
) {
    /** Shared by every registry made here, so their participants keep registration order. */
    private val order = AtomicLong()

    /** Declared outside any scenario: every scenario sees these. */
    private val shared = ParticipantRegistry(order)

    /** A registry for a new scenario's own participants. */
    fun newRegistry(): ParticipantRegistry = ParticipantRegistry(order)

    /** Declare [additional] where [scenario]'s captures look them up. */
    fun declare(
        scenario: LsdScenario,
        additional: List<Participant>,
    ) {
        synchronized(lock) { registryOf(scenario).declare(additional) }
    }

    /** The participant [ref] names in [scenario], created there when no one has it yet. */
    fun resolve(
        scenario: LsdScenario,
        ref: String,
    ): Participant = synchronized(lock) { registryOf(scenario).resolve(ref, sharedWith(scenario)) }

    /** The participants [events] of [scenario] refer to, in registration order. */
    fun usedBy(
        scenario: LsdScenario,
        events: List<SequenceEvent>,
    ): List<Participant> = synchronized(lock) { registryOf(scenario).usedBy(events, sharedWith(scenario)) }

    /** Forget the shared participants. Each scenario's own go with it. */
    fun clear() {
        synchronized(lock) { shared.clear() }
    }

    /** The default scenario uses the shared registry; a scenario its own. */
    private fun registryOf(scenario: LsdScenario): ParticipantRegistry = if (isDefault(scenario)) shared else scenario.participants

    private fun sharedWith(scenario: LsdScenario): ParticipantRegistry? = if (isDefault(scenario)) null else shared
}
