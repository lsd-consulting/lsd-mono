package io.github.lsdconsulting.lsd.mono.springboot

import io.github.lsdconsulting.lsd.mono.jvm.LsdContext
import io.github.lsdconsulting.lsd.mono.jvm.LsdScenario
import io.github.lsdconsulting.lsd.mono.jvm.domain.ScenarioError
import io.github.lsdconsulting.lsd.mono.jvm.domain.Status
import io.github.lsdconsulting.lsd.mono.springboot.SpringScenarios.guarded
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One request of an app in app mode (#225), as a scenario of its own: the filters begin it when a
 * request arrives that no running scenario owns, and end it once the reply is drawn.
 *
 * It is titled by the method and the raw path (`GET /orders/42`, without the query): the title is
 * given when the scenario begins, so LSD Studio can show it as it runs, and the route pattern is
 * not known until Spring has matched a handler. The same title completes it.
 */
internal class AppRequest private constructor(
    val scenario: LsdScenario,
    private val title: String,
) {
    private val ended = AtomicBoolean()

    /**
     * Completes the scenario, once, when the request is over: [failure] is what the request ended
     * with, [status] the reply's status if there was one, and [cancelled] says the caller went away
     * (a reactive server cancels the exchange). The scenario then stops being a running one.
     */
    fun end(
        failure: Throwable?,
        status: Int?,
        cancelled: Boolean = false,
    ) {
        if (!ended.compareAndSet(false, true)) return
        try {
            guarded(Unit) {
                when {
                    cancelled || (failure != null && wentAway(failure)) ->
                        scenario.complete(title, "The caller went away before the app replied.", Status.WARN)
                    failure != null ->
                        unwrapped(failure).let { cause ->
                            scenario.complete(title, null, Status.ERROR, ScenarioError.of(cause.javaClass.simpleName, cause))
                        }
                    status != null && status >= SERVER_ERROR ->
                        scenario.complete(title, null, Status.ERROR, ScenarioError.of("Server error", "The app replied ${statusLabel(status)}", null))
                    else -> scenario.complete(title)
                }
            }
        } finally {
            SpringScenarios.finished(scenario)
        }
    }

    companion object {
        /** Long enough for any real path; a path may be anything a caller sends. */
        const val MAX_TITLE = 200

        private const val SERVER_ERROR = 500
        private const val MAX_CAUSES = 8
        private val GONE = listOf("Broken pipe", "Connection reset", "Connection closed")

        private val WRAPPERS = setOf("jakarta.servlet.ServletException", "org.springframework.web.util.NestedServletException")

        /** By name, so this needs none of the servers (or Spring MVC) on its classpath. */
        private val GONE_CLASSES =
            setOf(
                "org.apache.catalina.connector.ClientAbortException",
                "org.eclipse.jetty.io.EofException",
                "org.springframework.web.context.request.async.AsyncRequestNotUsableException",
                "reactor.netty.channel.AbortedException",
            )

        /** A new request scenario, running, or null when app mode is off. */
        fun begin(
            method: String,
            path: String,
        ): AppRequest? =
            guarded(null) {
                val title = "$method $path".take(MAX_TITLE)
                LsdContext.instance.beginAppScenario(title)?.let { scenario ->
                    SpringScenarios.startedApp(scenario)
                    AppRequest(scenario, title)
                }
            }

        // By name, up the superclasses, so this needs none of the servers on its classpath, and a subclass counts too.
        private fun isWrapper(e: Throwable): Boolean =
            generateSequence<Class<*>>(e.javaClass) { it.superclass }.any { it.name in WRAPPERS }

        /** The exception the servlet container wrapped (`ServletException: Request processing failed`), for the error to name. Bounded: a cause chain may loop, and a wrapper is a few levels at most. */
        private fun unwrapped(failure: Throwable): Throwable {
            var cause = failure
            repeat(MAX_CAUSES) {
                if (!isWrapper(cause)) return cause
                cause = cause.cause?.takeIf { next -> next !== cause } ?: return cause
            }
            return cause
        }

        /** The caller is gone: the exchange was dropped, or a write to it failed because the connection is. */
        fun wentAway(e: Throwable): Boolean =
            generateSequence(e) { it.cause?.takeIf { cause -> cause !== it } }.take(MAX_CAUSES).any { cause ->
                cause.javaClass.name in GONE_CLASSES ||
                    (cause is IOException && GONE.any { it in cause.message.orEmpty() })
            }
    }
}
