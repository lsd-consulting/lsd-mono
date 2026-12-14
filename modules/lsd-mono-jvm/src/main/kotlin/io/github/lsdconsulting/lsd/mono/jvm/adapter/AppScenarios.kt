@file:OptIn(InternalLsdApi::class)

package io.github.lsdconsulting.lsd.mono.jvm.adapter

import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import io.github.lsdconsulting.lsd.mono.jvm.LsdScenario
import io.github.lsdconsulting.lsd.mono.jvm.domain.ScenarioError
import io.github.lsdconsulting.lsd.mono.jvm.domain.Status
import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties
import java.io.IOException

/**
 * How one request of an app in app mode ended: [failure] is what it ended with, [status] the
 * reply's status if there was one, [cancelled] says the caller went away (a reactive server
 * cancels the exchange), and [closedEarly] that a streamed reply was cut short.
 */
@InternalLsdApi
public class RequestOutcome(
    public val failure: Throwable?,
    public val status: Int?,
    public val cancelled: Boolean = false,
    public val closedEarly: Boolean = false,
)

/**
 * What every adapter completes an app-mode request scenario with (#225), so one request ends the
 * same way, WARN, ERROR or SUCCESS, whichever server drew it. An adapter says only what is
 * particular to its framework: which exceptions mean the caller went away, and which wrap the
 * exception that matters.
 */
@InternalLsdApi
public object AppScenarios {
    /** Long enough for any real path; a path may be anything a caller sends. */
    internal const val MAX_TITLE = 200

    internal const val SERVER_ERROR = 500

    /** Bounds every walk up a cause chain, which may loop, and a wrapper is a few levels at most. */
    internal const val MAX_CAUSES = 8

    internal const val WENT_AWAY = "The caller went away before the app replied."
    internal const val CUT_SHORT = "The reply was cut short before its end."

    private val GONE = listOf("Broken pipe", "Connection reset", "Connection closed")

    /** The title of a request's scenario, like GET /orders: the method and the path, without the query, kept short as a path may be anything. */
    public fun title(
        method: String,
        path: String,
    ): String = CallIds.label(method, path, "").take(MAX_TITLE)

    /** Matches an exception whose class is one of [names], by name, so an adapter needs none of those libraries. */
    public fun named(names: Set<String>): (Throwable) -> Boolean = { it.javaClass.name in names }

    /** Matches an exception that is, or extends, one of the classes in [names], by name, so a subclass counts too. */
    public fun extending(names: Set<String>): (Throwable) -> Boolean =
        { e -> generateSequence<Class<*>>(e.javaClass) { it.superclass }.any { it.name in names } }

    /**
     * Completes [scenario] under [title], the one it began with, for how the request ended:
     * - WARN when the caller went away: [RequestOutcome.cancelled], or a failure, or a cause of it, that
     *   [wentAway] says is (or an [IOException] for a broken pipe or a reset connection);
     * - ERROR when it failed, naming the exception inside any [unwrap] wrapper, or when the reply was a 5xx
     *   (its status described by [statusLabel]);
     * - WARN when the reply was [RequestOutcome.closedEarly];
     * - SUCCESS otherwise.
     */
    public fun complete(
        scenario: LsdScenario,
        title: String,
        outcome: RequestOutcome,
        wentAway: (Throwable) -> Boolean = { false },
        unwrap: (Throwable) -> Boolean = { false },
        statusLabel: (Int) -> String = Int::toString,
    ) {
        val verdict = verdict(outcome, wentAway, unwrap, statusLabel)
        scenario.complete(title, verdict.description, verdict.status, verdict.error)
    }

    internal class Verdict(
        val description: String?,
        val status: Status,
        val error: ScenarioError? = null,
    )

    internal fun verdict(
        outcome: RequestOutcome,
        wentAway: (Throwable) -> Boolean,
        unwrap: (Throwable) -> Boolean,
        statusLabel: (Int) -> String,
    ): Verdict {
        val failure = outcome.failure
        val status = outcome.status
        return when {
            outcome.cancelled || (failure != null && gone(failure, wentAway)) -> Verdict(WENT_AWAY, Status.WARN)
            failure != null ->
                unwrapped(failure, unwrap).let { cause ->
                    Verdict(null, Status.ERROR, ScenarioError.of(cause.javaClass.simpleName, cause, LsdProperties.hideStacktrace()))
                }
            status != null && status >= SERVER_ERROR ->
                Verdict(null, Status.ERROR, ScenarioError.of("Server error", "The app replied ${statusLabel(status)}", null))
            outcome.closedEarly -> Verdict(CUT_SHORT, Status.WARN)
            else -> Verdict(null, Status.SUCCESS)
        }
    }

    /** [e] and its causes, at most [MAX_CAUSES] of them, so a chain that loops cannot keep the walk going. */
    internal fun causes(e: Throwable): Sequence<Throwable> = generateSequence(e) { it.cause }.take(MAX_CAUSES)

    /** The caller is gone: the exchange was dropped, or a write to it failed because the connection is. */
    private fun gone(
        e: Throwable,
        wentAway: (Throwable) -> Boolean,
    ): Boolean =
        causes(e).any { cause ->
            wentAway(cause) || (cause is IOException && GONE.any { it in cause.message.orEmpty() })
        }

    /** The exception a framework wrapped (a servlet container's Request processing failed), for the error to name. */
    private fun unwrapped(
        failure: Throwable,
        unwrap: (Throwable) -> Boolean,
    ): Throwable {
        var cause = failure
        repeat(MAX_CAUSES) {
            if (!unwrap(cause)) return cause
            cause = cause.cause ?: return cause
        }
        return cause
    }
}
