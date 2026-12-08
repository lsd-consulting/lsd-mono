package io.github.lsdconsulting.lsd.mono.jvm.testing

import io.github.lsdconsulting.lsd.mono.jvm.LsdContext

/**
 * Ends the app mode run of [lsd], as the JVM's shutdown hook does at exit: the app report is written,
 * and no new app scenario begins until [LsdContext.clear]. For tests in other modules:
 * [LsdContext.finishAppReport] is internal, and an application never calls it.
 */
public fun finishAppRun(lsd: LsdContext = LsdContext.instance) {
    lsd.finishAppReport()
}
