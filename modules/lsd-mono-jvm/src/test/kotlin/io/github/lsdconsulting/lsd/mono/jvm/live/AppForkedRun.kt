package io.github.lsdconsulting.lsd.mono.jvm.live

import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import io.github.lsdconsulting.lsd.mono.jvm.LsdContext
import io.github.lsdconsulting.lsd.mono.jvm.domain.MessageType

/**
 * The main of the JVM [AppModeExitTest] forks, an "app" that handled one request, has another in
 * flight, says `ready` and waits to be ended from outside. It uses the shared context, as an
 * application's integration does, so the shutdown hook is the real one.
 */
@OptIn(InternalLsdApi::class)
internal object AppForkedRun {
    @JvmStatic
    fun main(args: Array<String>) {
        val lsd = LsdContext.instance
        val done = lsd.beginAppScenario("GET /orders")
        if (done != null) {
            done.bind().use { lsd.message("Browser", "Orders", "GET /orders", type = MessageType.ASYNCHRONOUS) }
            done.complete("GET /orders")
            val inFlight = checkNotNull(lsd.beginAppScenario("POST /orders"))
            inFlight.bind().use { lsd.message("Browser", "Orders", "POST /orders", type = MessageType.ASYNCHRONOUS) }
        }
        println(LiveForkedRun.READY)
        System.out.flush()
        Thread.sleep(120_000)
    }
}
