package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Message
import io.github.lsdconsulting.lsd.mono.jvm.domain.Participant
import io.github.lsdconsulting.lsd.mono.jvm.live.TestStudio
import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.report.model.testing.Json
import io.github.lsdconsulting.lsd.mono.report.model.testing.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.readText

/**
 * Captures made through the direct API while no scenario owns them, in app mode: they go into a
 * background scenario of the app run, which is bounded (#225 follow-up).
 */
@OptIn(InternalLsdApi::class, ExperimentalLsdStudioApi::class)
@LsdTestConfig
class AppModeIdleCapturesTest {
    @TempDir
    lateinit var tempDir: Path

    private fun reportFiles(): List<Path> =
        Files.list(tempDir).use { files -> files.filter { it.extension == "json" && it.name != "index.json" }.toList() }

    private fun appOn(studio: TestStudio) {
        System.setProperty(LsdProperties.OUTPUT_DIR, tempDir.toString())
        System.setProperty(LsdProperties.STUDIO_URL, studio.url)
        System.setProperty(LsdProperties.APP_MODE, "true")
        System.setProperty(LsdProperties.APP_NAME, "Orders app")
    }

    private fun scenarios(): List<JsonObject> =
        (Json.parse(reportFiles().single().readText()) as JsonObject).objects("scenarios")

    private fun labelsOf(scenario: JsonObject): List<String?> =
        scenario.objects("events").filter { it["kind"] == "message" }.map { it.string("label") }

    /** A capture on a plain thread, as a scheduled job would make it. */
    private fun idle(
        lsd: LsdContext,
        label: String,
    ) {
        val thread = Thread { lsd.call("Job", "Database", label) }
        thread.start()
        thread.join()
    }

    private fun titles(scenarios: List<JsonObject>) = scenarios.map { it.string("title") }

    @Test
    fun `idle captures are a background scenario of their own, completed as a success at exit`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            idle(lsd, "job 1")
            idle(lsd, "job 2")
            lsd.finishAppReport()

            val scenarios = scenarios()
            assertEquals(listOf("Background work"), titles(scenarios))
            assertEquals(listOf<String?>("job 1", "job 2"), labelsOf(scenarios.single()))
            assertEquals("success", scenarios.single().string("status"))
        }
    }

    @Test
    fun `a background scenario is rolled at exactly its fill, and the next begins with the capture after it`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            val max = 200 // the documented fill, not the constant
            val total = max * 2 + 5
            repeat(total) { idle(lsd, "job $it") }
            lsd.finishAppReport()

            val scenarios = scenarios()
            assertEquals(listOf("Background work", "Background work", "Background work"), titles(scenarios))
            assertEquals(listOf(max, max, 5), scenarios.map { labelsOf(it).size })
            assertEquals("job ${max - 1}", labelsOf(scenarios[0]).last())
            assertEquals("job $max", labelsOf(scenarios[1]).first())
            assertEquals((0 until total).map { "job $it" }, scenarios.flatMap { labelsOf(it) })
            assertEquals(listOf("success", "success", "success"), scenarios.map { it.string("status") })
        }
    }

    @Test
    fun `no capture is lost or doubled when many threads capture across the roll`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            val threads = 32
            val calls = IdleCaptures.MAX_CAPTURES
            val start = CountDownLatch(1)
            val workers =
                (0 until threads).map { thread ->
                    Thread {
                        start.await()
                        repeat(calls) { call -> lsd.message("Job", "Database", "call $thread-$call") }
                    }.also { it.start() }
                }
            start.countDown()
            workers.forEach { it.join() }
            lsd.finishAppReport()

            val labels = scenarios().flatMap { labelsOf(it) }.filterNotNull()
            val sent = (0 until threads).flatMap { thread -> (0 until calls).map { "call $thread-$it" } }
            assertEquals(sent.sorted(), labels.sorted(), "every capture is drawn once")
        }
    }

    @Test
    fun `a full scenario stays open while a capture is being added to it, and completes after`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            val first = checkNotNull(lsd.idle.target())
            val inside = CountDownLatch(1)
            val release = CountDownLatch(1)
            var openWhenAdded = false
            val adder =
                Thread {
                    lsd.idle.adding(first) { into ->
                        inside.countDown()
                        release.await()
                        openWhenAdded = into.addEvents(emptyList())
                        openWhenAdded
                    }
                }.also { it.start() }
            inside.await()

            repeat(IdleCaptures.MAX_CAPTURES) { checkNotNull(lsd.idle.target()) }
            assertTrue(lsd.isActive(first), "the full scenario is still open while its capture is being added")

            release.countDown()
            adder.join()
            assertTrue(openWhenAdded)
            assertFalse(lsd.isActive(first), "and complete once it is added")
        }
    }

    @Test
    fun `a capture aimed at a sealed background scenario that is not yet complete is drawn in the one now filling`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            val first = checkNotNull(lsd.idle.target())
            val inside = CountDownLatch(1)
            val release = CountDownLatch(1)
            val adder =
                Thread {
                    lsd.idle.adding(first) { into ->
                        inside.countDown()
                        release.await()
                        into.addEvents(emptyList())
                    }
                }.also { it.start() }
            inside.await()
            repeat(IdleCaptures.MAX_CAPTURES) { checkNotNull(lsd.idle.target()) }
            assertTrue(lsd.isActive(first), "sealed, and open while its adder is inside")

            var into: LsdScenario? = null
            lsd.idle.adding(first) {
                into = it
                it.addEvents(emptyList())
            }
            assertTrue(checkNotNull(into) !== first, "redirected to the scenario now filling")
            assertTrue(lsd.isActive(checkNotNull(into)))

            release.countDown()
            adder.join()
            assertFalse(lsd.isActive(first))
        }
    }

    @Test
    fun `exit waits for an adder inside its add, so a sealed background scenario is a success with every event`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            val first = checkNotNull(lsd.idle.target())
            val inside = CountDownLatch(1)
            val release = CountDownLatch(1)
            val adder =
                Thread {
                    lsd.idle.adding(first) { into ->
                        inside.countDown()
                        release.await()
                        into.addEvents(listOf(Message(id = "", from = "Job", to = "Database", label = "held capture")))
                    }
                }.also { it.start() }
            inside.await()
            repeat(IdleCaptures.MAX_CAPTURES) { checkNotNull(lsd.idle.target()) }

            val exit = Thread { lsd.finishAppReport() }.also { it.start() }
            // Exit is under way and waits for the adder.
            Thread.sleep(300)
            assertTrue(exit.isAlive, "exit waits while the adder is inside its add")
            assertTrue(lsd.isActive(first))

            release.countDown()
            adder.join()
            exit.join(10_000)

            val scenarios = scenarios()
            assertEquals(listOf("success", "success"), scenarios.map { it.string("status") }, titles(scenarios).toString())
            assertTrue(labelsOf(scenarios.first()).contains("held capture"), "the held capture is drawn")
        }
    }

    @Test
    fun `exit stops waiting for a stuck adder after its deadline, and writes the report with the scenario completed`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            lsd.idleExitWaitMillis = 200
            val first = checkNotNull(lsd.idle.target())
            val inside = CountDownLatch(1)
            val release = CountDownLatch(1)
            val adder =
                Thread {
                    lsd.idle.adding(first) { into ->
                        inside.countDown()
                        release.await()
                        into.addEvents(listOf(Message(id = "", from = "Job", to = "Database", label = "stuck capture")))
                    }
                }.also { it.start() }
            inside.await()
            repeat(IdleCaptures.MAX_CAPTURES) { checkNotNull(lsd.idle.target()) }

            val exit = Thread { lsd.finishAppReport() }.also { it.start() }
            exit.join(10_000)
            assertFalse(exit.isAlive, "exit gave up waiting for the stuck adder")

            val scenarios = scenarios()
            assertEquals(listOf("success", "success"), scenarios.map { it.string("status") }, titles(scenarios).toString())

            release.countDown()
            adder.join()
        }
    }

    @Test
    fun `a capture for a background scenario that is already complete is drawn in the one now filling`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            val first = checkNotNull(lsd.idle.target())
            repeat(IdleCaptures.MAX_CAPTURES) { checkNotNull(lsd.idle.target()) }
            assertFalse(lsd.isActive(first))

            var into: LsdScenario? = null
            assertTrue(
                lsd.idle.adding(first) {
                    into = it
                    it.addEvents(emptyList())
                },
            )
            assertTrue(checkNotNull(into) !== first)
            assertTrue(lsd.isActive(checkNotNull(into)))
        }
    }

    @Test
    fun `when the report is over its limit, background scenarios are dropped before request scenarios`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            lsd.appMaxScenarios = 3
            checkNotNull(lsd.beginAppScenario("GET /first")).complete("GET /first")
            repeat(IdleCaptures.MAX_CAPTURES * 2) { idle(lsd, "job $it") }
            checkNotNull(lsd.beginAppScenario("GET /second")).complete("GET /second")
            checkNotNull(lsd.beginAppScenario("GET /third")).complete("GET /third")
            lsd.finishAppReport()

            // The first request is the oldest scenario, but both background scenarios go before any request does.
            assertEquals(listOf("2 earlier background scenarios not kept", "GET /first", "GET /second", "GET /third"), titles(scenarios()))
        }
    }

    @Test
    fun `when the report is over its limit and holds only background scenarios, the oldest background scenarios are dropped`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            lsd.appMaxScenarios = 2
            // Four background scenarios: three full ones and the one still filling at exit.
            repeat(IdleCaptures.MAX_CAPTURES * 3 + 5) { idle(lsd, "job $it") }
            lsd.finishAppReport()

            val scenarios = scenarios()
            assertEquals(listOf("2 earlier background scenarios not kept", "Background work", "Background work"), titles(scenarios))
            assertEquals("job ${IdleCaptures.MAX_CAPTURES * 2}", labelsOf(scenarios[1]).first())
            assertEquals("job ${IdleCaptures.MAX_CAPTURES * 3 + 4}", labelsOf(scenarios[2]).last())
        }
    }

    @Test
    fun `a background scenario that arrives when the report is full of request scenarios is the one dropped`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            lsd.appMaxScenarios = 2
            checkNotNull(lsd.beginAppScenario("GET /first")).complete("GET /first")
            checkNotNull(lsd.beginAppScenario("GET /second")).complete("GET /second")
            idle(lsd, "late job")
            lsd.finishAppReport()

            assertEquals(listOf("1 earlier background scenario not kept", "GET /first", "GET /second"), titles(scenarios()))
        }
    }

    @Test
    fun `the not-kept note counts request and background scenarios apart`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            lsd.appMaxScenarios = 2
            checkNotNull(lsd.beginAppScenario("GET /first")).complete("GET /first")
            // Two background scenarios completed as they fill, and one still filling at exit.
            repeat(IdleCaptures.MAX_CAPTURES * 2 + 5) { idle(lsd, "job $it") }
            checkNotNull(lsd.beginAppScenario("GET /second")).complete("GET /second")
            checkNotNull(lsd.beginAppScenario("GET /third")).complete("GET /third")
            lsd.finishAppReport()

            // Dropped: three background scenarios (two rolled, one still filling at exit), then the oldest request.
            assertEquals(listOf("1 earlier scenario and 3 background scenarios not kept", "GET /second", "GET /third"), titles(scenarios()))
        }
    }

    @Test
    fun `after the report is written, an idle capture begins no scenario`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            idle(lsd, "job 1")
            lsd.finishAppReport()
            idle(lsd, "after exit")

            assertEquals(listOf<String?>("job 1"), labelsOf(scenarios().single()))
            assertEquals(null, lsd.idle.target())
        }
    }

    @Test
    fun `clear starts again, so idle captures after it are drawn in a scenario of the new run`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            idle(lsd, "before")
            lsd.clear()
            idle(lsd, "after")
            lsd.finishAppReport()

            val scenarios = scenarios()
            assertEquals(listOf("Background work"), titles(scenarios))
            assertEquals(listOf<String?>("after"), labelsOf(scenarios.single()))
        }
    }

    @Test
    fun `declaring a participant is not a capture and begins no background scenario`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            lsd.addParticipants(Participant("Api", id = "api"))
            lsd.finishAppReport()

            assertEquals(emptyList<Path>(), reportFiles())
        }
    }

    @Test
    fun `completing a scenario when none is running begins no background scenario`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            lsd.completeScenario("Done")
            lsd.finishAppReport()

            assertEquals(emptyList<Path>(), reportFiles())
        }
    }

    @Test
    fun `idle captures between requests are between them in the report, and no request has them`() {
        TestStudio().use { studio ->
            appOn(studio)
            val lsd = LsdContext()
            val first = checkNotNull(lsd.beginAppScenario("GET /first"))
            first.complete("GET /first")
            idle(lsd, "idle job")
            val second = checkNotNull(lsd.beginAppScenario("GET /second"))
            second.complete("GET /second")
            lsd.finishAppReport()

            val scenarios = scenarios()
            assertEquals(listOf("GET /first", "Background work", "GET /second"), titles(scenarios))
            assertEquals(emptyList<String?>(), labelsOf(scenarios.first()))
            assertEquals(listOf<String?>("idle job"), labelsOf(scenarios[1]))
            assertEquals(emptyList<String?>(), labelsOf(scenarios.last()))
        }
    }

    @Test
    fun `in test mode, an idle capture still goes to the default scenario and is in no report`() {
        val lsd = LsdContext()
        idle(lsd, "idle job")
        val test = lsd.beginScenario(reportKey = "r", key = "test", bindCurrentThread = false)
        test.complete("test")
        val report = lsd.completeReport("r", "r")
        val scenarios = (Json.parse(report.reportJson.readText()) as JsonObject).objects("scenarios")
        // As before: with no scenario running, the unbound capture is taken over by the next scenario begun.
        assertEquals(listOf<String?>("idle job"), labelsOf(scenarios.single()))
    }
}
