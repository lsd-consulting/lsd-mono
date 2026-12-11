package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.live.TestStudio
import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.report.model.testing.Json
import io.github.lsdconsulting.lsd.mono.report.model.testing.JsonObject
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.readText

/**
 * App mode (#225), core slice: a running application is one report with a scenario per unit of
 * work, streamed to LSD Studio, and written when the JVM exits ([LsdContext.finishAppReport] is
 * what the exit hook runs; [AppModeExitTest] ends a real JVM).
 */
@OptIn(InternalLsdApi::class, ExperimentalLsdStudioApi::class)
@LsdTestConfig
class AppModeTest {
    @TempDir
    lateinit var tempDir: Path

    private fun reportFiles(): List<Path> =
        Files.list(tempDir).use { files -> files.filter { it.extension == "json" && it.name != "index.json" }.toList() }

    private fun types(frames: List<String>): List<String?> = frames.map { (Json.parse(it) as JsonObject).string("type") }

    private fun awaitFrames(
        studio: TestStudio,
        done: (List<String>) -> Boolean,
    ) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done(studio.frames.toList())) {
            check(System.nanoTime() < until) { "LSD Studio did not get the frames in time: ${types(studio.frames)}" }
            Thread.sleep(10)
        }
    }

    private fun appOn(studio: TestStudio) {
        System.setProperty(LsdProperties.OUTPUT_DIR, tempDir.toString())
        System.setProperty(LsdProperties.STUDIO_URL, studio.url)
        System.setProperty(LsdProperties.APP_MODE, "true")
        System.setProperty(LsdProperties.APP_NAME, "Orders app")
    }

    /** One request: a scenario with a call and its reply, as an integration would run it. */
    private fun request(
        lsd: LsdContext,
        title: String,
    ) {
        val scenario = checkNotNull(lsd.beginAppScenario(title)) { "app mode is on" }
        scenario.bind().use {
            lsd.call("Browser", "Orders", title).reply("200")
        }
        scenario.complete(title)
    }

    private fun scenarios(): List<JsonObject> =
        (Json.parse(reportFiles().single().readText()) as JsonObject).objects("scenarios")

    @Test
    fun `app mode is off by default, with a Studio URL or without one`() {
        TestStudio().use { studio ->
            System.setProperty(LsdProperties.STUDIO_URL, studio.url)
            assertNull(LsdContext().beginAppScenario("GET /orders"), "a Studio URL alone does not turn it on")
            System.clearProperty(LsdProperties.STUDIO_URL)
            System.setProperty(LsdProperties.APP_MODE, "true")
            assertNull(LsdContext().beginAppScenario("GET /orders"), "app mode alone does nothing without a Studio URL")
            assertEquals(0, studio.connections.get())
        }
    }

    @Test
    fun `each request is a scenario streamed to Studio as it runs, under the app's name`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            val scenario = checkNotNull(lsd.beginAppScenario("GET /orders"))
            scenario.bind().use { lsd.call("Browser", "Orders", "GET /orders").reply("200") }
            // The request has not finished, yet its settled events are with Studio.
            awaitFrames(studio) { types(it).count { t -> t == "event" } == 2 }
            assertEquals(listOf("hello", "scenario.start", "event", "event"), types(studio.frames))
            assertEquals("Orders app", (Json.parse(studio.frames.first()) as JsonObject).string("title"))
            scenario.complete("GET /orders")
            request(lsd, "POST /orders")
            awaitFrames(studio) { types(it).count { t -> t == "scenario.end" } == 2 }
            assertEquals(1, studio.connections.get(), "one socket for the whole run")
            assertEquals(emptyList<Path>(), reportFiles(), "no file until the run ends")
            assertTrue(lsd.exitHookRegistered, "the open report keeps the shutdown hook")
            lsd.finishAppReport()
            assertHookGone(lsd)
        }
    }

    private fun assertHookGone(lsd: LsdContext) {
        assertFalse(lsd.exitHookRegistered, "no shutdown hook is left once the app report is written")
    }

    @Test
    fun `the report is titled as Studio was, even if the app name changes before the exit`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            request(lsd, "GET /orders")
            System.setProperty(LsdProperties.APP_NAME, "Renamed later")
            lsd.finishAppReport()

            assertEquals("Orders app", (Json.parse(reportFiles().single().readText()) as JsonObject).string("title"))
        }
    }

    @Test
    fun `after the report is written no new scenario begins, and no second Studio connection opens`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            request(lsd, "GET /orders")
            lsd.finishAppReport()
            assertTrue(studio.awaitClosed())

            assertNull(lsd.beginAppScenario("GET /late"), "the run is closing")
            Thread.sleep(200)
            assertEquals(1, studio.connections.get(), "no second Studio report")
            assertEquals(1, reportFiles().size)
            assertHookGone(lsd)
        }
    }

    @Test
    fun `the report keeps the scenario that began last, not the one that completed last`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            lsd.appMaxScenarios = 1
            val a = checkNotNull(lsd.beginAppScenario("A began first"))
            val b = checkNotNull(lsd.beginAppScenario("B began second"))
            b.complete("B began second")
            a.complete("A began first")
            lsd.finishAppReport()

            assertEquals(listOf("1 earlier scenario not kept", "B began second"), scenarios().map { it.string("title") })
        }
    }

    @Test
    fun `the report is written when the run ends, with every request in the order they began`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            request(lsd, "GET /orders")
            request(lsd, "POST /orders")
            lsd.finishAppReport()

            assertEquals("Orders app", (Json.parse(reportFiles().single().readText()) as JsonObject).string("title"))
            assertEquals(listOf("GET /orders", "POST /orders"), scenarios().map { it.string("title") })
            assertTrue(studio.awaitClosed(), "the stream is finished")
            assertEquals(
                listOf("hello", "scenario.start", "event", "event", "scenario.end", "scenario.start", "event", "event", "scenario.end", "report.done"),
                types(studio.frames),
            )
            assertNotNull(Files.list(tempDir).use { f -> f.filter { it.name == "index.html" }.findFirst().orElse(null) }, "the index lists it")
        }
    }

    @Test
    fun `a request still running at exit is completed as a warning under its own title`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            val open = checkNotNull(lsd.beginAppScenario("GET /slow"))
            open.bind().use { lsd.call("Browser", "Orders", "GET /slow") }
            lsd.finishAppReport()

            val scenario = scenarios().single()
            assertEquals("GET /slow", scenario.string("title"))
            assertEquals("warn", scenario.string("status"))
        }
    }

    @Test
    fun `the report keeps the last scenarios and says how many it dropped`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            lsd.appMaxScenarios = 2
            (1..5).forEach { request(lsd, "GET /orders/$it") }
            lsd.finishAppReport()

            assertEquals(listOf("3 earlier scenarios not kept", "GET /orders/4", "GET /orders/5"), scenarios().map { it.string("title") })
            // Studio was sent every one of them as it happened.
            assertTrue(studio.awaitClosed())
            assertEquals(5, types(studio.frames).count { it == "scenario.start" })
        }
    }

    /** What `beginAppScenario` does before it asks app mode to admit the scenario: registers it in the run's report. */
    private fun registerWithoutAdmitting(lsd: LsdContext): LsdScenario {
        val registry = LsdContext::class.java
            .getDeclaredField("scenarios")
            .apply { isAccessible = true }
            .get(lsd) as ScenarioRegistry
        return registry.begin(AppMode.REPORT_KEY, "unadmitted-" + System.nanoTime(), bindCurrentThread = false)
    }

    @Test
    fun `a begin that registered but was not admitted when the exit started is not a ghost scenario`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            request(lsd, "GET /orders")
            val unadmitted = registerWithoutAdmitting(lsd)
            lsd.finishAppReport()

            assertEquals(listOf("GET /orders"), scenarios().map { it.string("title") }, "no WARN scenario titled with a key")
            unadmitted.discard()
        }
    }

    @Test
    fun `begin, discard, finish writes no empty report`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            checkNotNull(lsd.beginAppScenario("GET /orders")).discard()
            lsd.finishAppReport()
            assertEquals(emptyList<Path>(), reportFiles())
            assertHookGone(lsd)
        }
    }

    @Test
    fun `begin, complete, clear, finish writes no empty report`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            request(lsd, "GET /orders")
            lsd.clear()
            lsd.finishAppReport()
            assertEquals(emptyList<Path>(), reportFiles())
        }
    }

    @Test
    fun `a run that never began a scenario writes nothing`() {
        TestStudio().use { studio ->
            appOn(studio)
            LsdContext().finishAppReport()
            assertEquals(emptyList<Path>(), reportFiles())
            assertEquals(0, studio.connections.get())
        }
    }

    @Test
    fun `finishing twice writes the report once`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            request(lsd, "GET /orders")
            lsd.finishAppReport()
            val written = reportFiles().single()
            val before = Files.readAllBytes(written)
            lsd.finishAppReport()
            assertArrayEquals(before, Files.readAllBytes(written))
            assertHookGone(lsd)
            assertEquals(1, types(studio.frames).count { it == "report.done" })
        }
    }

    @Test
    fun `clear forgets a run that has finished, so a test can begin another`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            request(lsd, "GET /orders")
            lsd.finishAppReport()
            assertNull(lsd.beginAppScenario("GET /orders"), "the run is over")
            assertFalse(lsd.exitHookRegistered)

            lsd.clear()

            val again = checkNotNull(lsd.beginAppScenario("GET /orders")) { "clear starts a new run" }
            assertTrue(lsd.exitHookRegistered, "the new run is open again")
            again.discard()
            lsd.finishAppReport()
            assertHookGone(lsd)
        }
    }

    @Test
    fun `clear forgets the report title too, so the next run takes the name set by then`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            request(lsd, "GET /orders")
            lsd.finishAppReport()

            lsd.clear()
            val first = reportFiles().single()
            System.setProperty(LsdProperties.APP_NAME, "Renamed app")
            request(lsd, "GET /orders")
            lsd.finishAppReport()

            val second = reportFiles().single { it != first }
            assertEquals("Renamed app", (Json.parse(second.readText()) as JsonObject).string("title"))
        }
    }

    private fun labelsOf(scenario: JsonObject): List<String?> =
        scenario.objects("events").filter { it["kind"] == "message" }.map { it.string("label") }

    @Test
    fun `work that belongs to no scenario is not drawn into the only app scenario running`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            val held = checkNotNull(lsd.beginAppScenario("GET /held"))
            // A scheduled job, or a plain thread: no scenario is bound to it.
            val thread = Thread { lsd.call("Job", "Database", "a background query") }
            thread.start()
            thread.join()
            assertNull(lsd.runningScenario(), "an app scenario is not the one running scenario")
            held.complete("GET /held")
            lsd.finishAppReport()

            val scenarios = scenarios()
            assertEquals(listOf("GET /held", "Background work"), scenarios.map { it.string("title") })
            assertEquals(emptyList<String?>(), labelsOf(scenarios.first()))
            assertEquals(listOf<String?>("a background query"), labelsOf(scenarios.last()))
        }
    }

    @Test
    fun `a capture made while no request is running is not drawn into the next request`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            request(lsd, "GET /first")
            // An idle app: a scheduled job, on a plain thread, with no request in flight.
            val thread = Thread { lsd.call("Job", "Database", "an idle background query") }
            thread.start()
            thread.join()
            val next = checkNotNull(lsd.beginAppScenario("GET /next"))
            next.complete("GET /next")
            lsd.finishAppReport()

            val scenarios = scenarios()
            assertEquals(listOf("GET /first", "Background work", "GET /next"), scenarios.map { it.string("title") })
            assertEquals(listOf<String?>("an idle background query"), labelsOf(scenarios[1]))
            assertEquals(emptyList<String?>(), labelsOf(scenarios.last()))
        }
    }

    @Test
    fun `outside app mode, work that belongs to no scenario still goes to the only running test scenario`() {
        val lsd = LsdContext()
        val test = lsd.beginScenario(reportKey = "r", key = "test", bindCurrentThread = false)
        val thread = Thread { lsd.call("Job", "Database", "a background query") }
        thread.start()
        thread.join()
        assertEquals(test, lsd.runningScenario())
        test.complete("test")
        val report = lsd.completeReport("r", "r")
        val scenarios = (Json.parse(report.reportJson.readText()) as JsonObject).objects("scenarios")
        assertEquals(listOf("a background query"), labelsOf(scenarios.single()))
    }
}
