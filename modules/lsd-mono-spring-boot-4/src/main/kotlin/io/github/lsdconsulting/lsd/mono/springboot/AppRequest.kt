package io.github.lsdconsulting.lsd.mono.springboot

import io.github.lsdconsulting.lsd.mono.jvm.LsdContext
import io.github.lsdconsulting.lsd.mono.jvm.LsdScenario
import io.github.lsdconsulting.lsd.mono.jvm.adapter.AppScenarios
import io.github.lsdconsulting.lsd.mono.jvm.adapter.RequestOutcome
import io.github.lsdconsulting.lsd.mono.springboot.SpringScenarios.guarded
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
     * with, [status] the reply's status if there was one, [cancelled] says the caller went away
     * (a reactive server cancels the exchange), and [closedEarly] that a streamed reply was cut
     * short. The scenario then stops being a running one.
     */
    fun end(
        failure: Throwable?,
        status: Int?,
        cancelled: Boolean = false,
        closedEarly: Boolean = false,
    ) {
        if (!ended.compareAndSet(false, true)) return
        try {
            guarded(Unit) {
                AppScenarios.complete(
                    scenario,
                    title,
                    RequestOutcome(failure, status, cancelled = cancelled, closedEarly = closedEarly),
                    wentAway = GONE,
                    unwrap = WRAPPER,
                    statusLabel = ::statusLabel,
                )
            }
        } finally {
            SpringScenarios.finished(scenario)
        }
    }

    companion object {
        /** By name, so this needs none of the servers (or Spring MVC) on its classpath. */
        private val GONE =
            AppScenarios.named(
                setOf(
                    "org.apache.catalina.connector.ClientAbortException",
                    "org.eclipse.jetty.io.EofException",
                    "org.springframework.web.context.request.async.AsyncRequestNotUsableException",
                    "reactor.netty.channel.AbortedException",
                ),
            )

        /** What the servlet container wraps the app's exception in; by name, and a subclass counts too. */
        private val WRAPPER = AppScenarios.extending(setOf("jakarta.servlet.ServletException"))

        /** A new request scenario, running, or null when app mode is off. */
        fun begin(
            method: String,
            path: String,
        ): AppRequest? =
            guarded(null) {
                val title = AppScenarios.title(method, path)
                LsdContext.instance.beginAppScenario(title)?.let { scenario ->
                    SpringScenarios.startedApp(scenario)
                    AppRequest(scenario, title)
                }
            }
    }
}
