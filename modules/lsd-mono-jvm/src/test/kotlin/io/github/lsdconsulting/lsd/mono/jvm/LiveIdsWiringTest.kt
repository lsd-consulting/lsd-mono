
package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.live.TestStudio
import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.report.model.testing.Json
import io.github.lsdconsulting.lsd.mono.report.model.testing.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The ids of what the default-wired context streams to LSD Studio, when ids are deterministic (R4):
 * live capture is given the context after it is built, so its frames must still carry the ids the
 * context's own generator gave.
 */
@OptIn(InternalLsdApi::class, ExperimentalLsdStudioApi::class)
@LsdTestConfig(deterministicIds = true)
class LiveIdsWiringTest {
    @Test
    fun `the frames streamed to Studio carry the context's deterministic ids`() {
        TestStudio().use { studio ->
            System.setProperty(LsdProperties.STUDIO_URL, studio.url)
            val lsd = LsdContext()
            lsd.reportTitle("checkout", "Checkout")
            val pays = lsd.beginScenario("checkout")
            lsd.scenarioTitle(pays, "Pays")
            lsd.call("customer", "checkout", "POST /checkout").reply("200")
            lsd.completeScenario("Pays")
            lsd.completeReport("Checkout", "checkout")
            assertTrue(studio.awaitClosed(), "the stream ends")

            val frames = studio.frames.map { Json.parse(it) as JsonObject }
            val events = frames.filter { it.string("type") == "event" }.map { checkNotNull(it.obj("event")) }
            assertEquals(listOf("1", "2"), events.map { it.string("id") }, "event ids come from the context's deterministic generator")
            assertEquals(listOf("1"), frames.filter { it.string("type") == "scenario.start" }.map { it.string("scenarioId") })
        }
    }
}
