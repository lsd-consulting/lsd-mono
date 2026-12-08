package io.github.lsdconsulting.lsd.mono.jvm.live

import io.github.lsdconsulting.lsd.mono.jvm.report.ReportJsonMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/** No report opens a stream once the JVM starts exiting, so app mode's exit report is not followed by a second one (#225). */
class LiveExitOrderTest {
    private val ids = AtomicInteger()

    private class NoHooks : LiveExitHooks {
        override fun add(hook: Thread) {}

        override fun remove(hook: Thread) {}
    }

    @Test
    fun `a report that begins while the exit writes the app report opens no stream`() {
        TestStudio().use { studio ->
            lateinit var live: LiveCapture
            var connectionsInBeforeExit = -1
            live =
                LiveCapture(
                    LiveFrames(ReportJsonMapper { "id${ids.incrementAndGet()}" }),
                    url = { studio.url },
                    flushTimeout = Duration.ofSeconds(5),
                    exitHooks = NoHooks(),
                    beforeExit = {
                        // What a request that begins during the shutdown hooks would do.
                        live.begun("late")
                        Thread.sleep(300)
                        connectionsInBeforeExit = studio.connections.get()
                    },
                )
            live.flushOnExit()
            assertEquals(0, connectionsInBeforeExit, "no stream opens once the exit has started")
            assertEquals(0, studio.connections.get())
        }
    }
}
