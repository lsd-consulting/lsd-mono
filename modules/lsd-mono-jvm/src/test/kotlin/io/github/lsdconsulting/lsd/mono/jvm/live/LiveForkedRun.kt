package io.github.lsdconsulting.lsd.mono.jvm.live

import io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi
import io.github.lsdconsulting.lsd.mono.jvm.LsdContext
import io.github.lsdconsulting.lsd.mono.jvm.domain.MessageType

/**
 * The main of the JVM [LiveExitTest] forks, to be ended from outside. It runs one scenario against
 * the LSD Studio at `lsd.mono.studio.url` (if set), says `ready` on its output, and then either
 * waits to be killed (`killed`) or completes the scenario and its report and exits (`clean`).
 */
@OptIn(InternalLsdApi::class)
internal object LiveForkedRun {
    const val READY = "ready"

    @JvmStatic
    fun main(args: Array<String>) {
        val lsd = LsdContext()
        lsd.reportTitle("forked", "Forked run")
        lsd.scenario("Killed or finished", reportKey = "forked") {
            lsd.message("Web", "Api", "first call", type = MessageType.ASYNCHRONOUS)
            lsd.message("Api", "Db", "second call", type = MessageType.ASYNCHRONOUS)
            if (args.single() == "killed") {
                println(READY)
                System.out.flush()
                // Only a kill ends this: the exit hook has to finish the report.
                Thread.sleep(120_000)
            }
        }
        lsd.completeReport("Forked run", "forked")
        println(READY)
    }
}
