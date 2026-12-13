package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Scenario
import io.github.lsdconsulting.lsd.mono.jvm.domain.Status
import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdProperties
import io.github.lsdconsulting.lsd.mono.jvm.report.HtmlReportSink
import io.github.lsdconsulting.lsd.mono.jvm.report.ReportSink
import io.github.lsdconsulting.lsd.mono.jvm.report.WrittenReport
import io.github.lsdconsulting.lsd.mono.jvm.report.reportWriter
import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.report.model.ReportJson
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * What an [LsdContext] is given rather than builds: the listeners that follow its scenarios and the
 * sink that writes its reports (R4). Each test makes a context of its own, with fakes, so none
 * needs the shared instance, LSD Studio or a report on disk.
 */
@OptIn(InternalLsdApi::class)
@LsdTestConfig
class ContextCollaboratorsTest {
    @TempDir
    lateinit var tempDir: Path

    private val records = ArrayList<LogRecord>()
    private val handler =
        object : Handler() {
            override fun publish(record: LogRecord) {
                synchronized(records) { records += record }
            }

            override fun flush() = Unit

            override fun close() = Unit
        }
    private val logger = Logger.getLogger(LsdContext::class.java.name)

    @BeforeEach
    fun listen() {
        logger.addHandler(handler)
    }

    @AfterEach
    fun stopListening() {
        logger.removeHandler(handler)
    }

    /** Notes what it is told, in order, as one line each. */
    private class Recorder(
        private val tag: String = "",
        private val shared: MutableList<String> = CopyOnWriteArrayList(),
    ) : ScenarioListener {
        val events: MutableList<String> get() = shared
        val scenarios = CopyOnWriteArrayList<Any>()
        var snapshot: ((String) -> Scenario?)? = null
        var stored: Scenario? = null
        var hook = false

        private fun note(line: String) {
            shared += tag + line
        }

        override fun title(
            reportKey: String?,
            title: String,
        ) = note("title $reportKey $title")

        override fun begun(reportKey: String?) = note("begun $reportKey")

        override fun started(
            reportKey: String?,
            scenario: Any,
            title: String,
            snapshot: (title: String) -> Scenario?,
        ) {
            scenarios += scenario
            this.snapshot = snapshot
            note("started $reportKey $title")
        }

        override fun captured(scenario: Any) {
            scenarios += scenario
            note("captured")
        }

        override fun completed(
            reportKey: String?,
            stored: Scenario,
            scenario: Any?,
        ) {
            this.stored = stored
            scenario?.let { scenarios += it }
            note("completed $reportKey ${stored.title} ${stored.status}")
        }

        override fun discarded(scenario: Any) {
            scenarios += scenario
            note("discarded")
        }

        override fun written(reportKey: String?) = note("written $reportKey")

        override fun syncExitHook() = note("sync")

        override val exitHookRegistered: Boolean get() = hook
    }

    /** Throws on everything it is told. */
    private class Failing : ScenarioListener {
        override fun title(
            reportKey: String?,
            title: String,
        ) = error("title")

        override fun begun(reportKey: String?) = error("begun")

        override fun started(
            reportKey: String?,
            scenario: Any,
            title: String,
            snapshot: (title: String) -> Scenario?,
        ) = error("started")

        override fun captured(scenario: Any) = error("captured")

        override fun completed(
            reportKey: String?,
            stored: Scenario,
            scenario: Any?,
        ) = error("completed")

        override fun discarded(scenario: Any) = error("discarded")

        override fun written(reportKey: String?) = error("written")

        override fun syncExitHook() = error("sync")

        override val exitHookRegistered: Boolean get() = error("hook")
    }

    /** Another listener that throws on everything it is told. */
    private class AlsoFailing : ScenarioListener {
        override fun begun(reportKey: String?) = error("begun")

        override fun captured(scenario: Any) = error("captured")

        override fun completed(
            reportKey: String?,
            stored: Scenario,
            scenario: Any?,
        ) = error("completed")

        override fun written(reportKey: String?) = error("written")
    }

    private class Written(
        val title: String,
        val scenarioTitles: List<String>,
        val outputDir: Path,
        val reportKey: String?,
        val fileTitle: String,
    )

    /** Notes each report and index it is asked for, and returns made-up paths. */
    private class RecordingSink(
        private val failWith: Throwable? = null,
    ) : ReportSink {
        val reports = CopyOnWriteArrayList<Written>()
        val indexes = CopyOnWriteArrayList<List<WrittenReport>>()

        override fun writeReport(
            report: ReportJson,
            outputDir: Path,
            reportKey: String?,
            fileTitle: String,
        ): WrittenReport {
            failWith?.let { throw it }
            reports += Written(report.title, report.scenarios.map { it.title }, outputDir, reportKey, fileTitle)
            return WrittenReport(outputDir.resolve("$fileTitle.html"), outputDir.resolve("$fileTitle.json"), record = "record-${reports.size}")
        }

        override fun writeIndex(
            outputDir: Path,
            written: List<WrittenReport>,
        ): Path {
            indexes += written
            return outputDir.resolve("fake-index.html")
        }
    }

    private fun oneScenario(
        lsd: LsdContext,
        title: String = "Place an order",
        reportKey: String? = "orders",
    ): LsdScenario {
        val scenario = lsd.beginScenario(reportKey = reportKey, bindCurrentThread = false)
        scenario.bind().use { lsd.call("Browser", "Shop", "POST /orders") }
        scenario.complete(title)
        return scenario
    }

    private fun appOn() {
        System.setProperty(LsdProperties.APP_MODE, "true")
        System.setProperty(LsdProperties.STUDIO_URL, "ws://127.0.0.1:1/ws/captures")
        System.setProperty(LsdProperties.APP_NAME, "Orders app")
    }

    // The listeners

    @Test
    fun `a scenario's life is told to its listener, step by step`() {
        val recorder = Recorder()
        val lsd = LsdContext(listOf(recorder), RecordingSink())

        val scenario = oneScenario(lsd)
        lsd.completeReport("Orders", "orders")

        assertEquals(
            listOf("begun orders", "captured", "completed orders Place an order SUCCESS", "written orders"),
            recorder.events,
        )
        assertTrue(recorder.scenarios.all { it === scenario }, "it is told of the scenario itself, not a copy")
    }

    @Test
    fun `what a listener is told it completed is the scenario as stored, with its status`() {
        val recorder = Recorder()
        val lsd = LsdContext(listOf(recorder), RecordingSink())
        val scenario = lsd.beginScenario(reportKey = "orders", bindCurrentThread = false)
        scenario.complete("Declined", "card rejected", Status.WARN)

        val stored = checkNotNull(recorder.stored)
        assertEquals("Declined", stored.title)
        assertEquals(Status.WARN, stored.status)
        assertEquals("card rejected", stored.description)
    }

    @Test
    fun `a discarded scenario is told as discarded, and never as completed`() {
        val recorder = Recorder()
        val lsd = LsdContext(listOf(recorder), RecordingSink())
        val scenario = lsd.beginScenario(reportKey = "orders", bindCurrentThread = false)
        scenario.discard()

        assertEquals(listOf("begun orders", "discarded"), recorder.events)
        assertSame(scenario, recorder.scenarios.single())
    }

    @Test
    fun `a scenario given a title is told as started, with a way to see it as it is so far`() {
        val recorder = Recorder()
        val lsd = LsdContext(listOf(recorder), RecordingSink())
        val scenario = lsd.beginScenario(reportKey = "orders", bindCurrentThread = false)
        lsd.reportTitle("orders", "Orders")
        lsd.scenarioTitle(scenario, "Place an order")
        scenario.bind().use { lsd.call("Browser", "Shop", "POST /orders") }

        assertEquals(listOf("begun orders", "title orders Orders", "started orders Place an order", "captured"), recorder.events)
        val soFar = checkNotNull(recorder.snapshot)("Renamed")
        assertEquals("Renamed", soFar?.title)
        assertEquals(1, soFar?.events?.size, "what it has captured so far")

        scenario.complete("Place an order")
        assertNull(checkNotNull(recorder.snapshot)("Late"), "nothing once it has completed")
    }

    @Test
    fun `every listener hears every step, in the order they were given`() {
        val order = CopyOnWriteArrayList<String>()
        val first = Recorder("first: ", order)
        val second = Recorder("second: ", order)
        val lsd = LsdContext(listOf(first, second), RecordingSink())

        oneScenario(lsd)
        lsd.completeReport("Orders", "orders")

        assertEquals(first.events.size, second.events.size)
        assertEquals(
            listOf("first: begun orders", "second: begun orders", "first: captured", "second: captured"),
            order.take(4),
        )
        assertEquals(listOf("first: written orders", "second: written orders"), order.takeLast(2))
    }

    @Test
    fun `a context with no listeners still captures and writes its reports`() {
        val sink = RecordingSink()
        val lsd = LsdContext(emptyList(), sink)

        oneScenario(lsd)
        val files = lsd.completeReport("Orders", "orders")

        assertEquals(listOf("Place an order"), sink.reports.single().scenarioTitles)
        assertNotNull(files)
    }

    @Test
    fun `a listener that fails never fails the capture or the others, and is warned about once`() {
        val recorder = Recorder()
        val sink = RecordingSink()
        val lsd = LsdContext(listOf(Failing(), recorder), sink)

        oneScenario(lsd)
        oneScenario(lsd, "Another")
        lsd.completeReport("Orders", "orders")
        lsd.clear()

        assertEquals(listOf("Place an order", "Another"), sink.reports.single().scenarioTitles, "the report is as complete as ever")
        assertTrue(recorder.events.containsAll(listOf("begun orders", "captured", "written orders", "sync")), recorder.events.toString())
        val warnings = synchronized(records) { records.filter { it.level == Level.WARNING && "(listener " in it.message } }
        assertEquals(1, warnings.size, "the first failure is warned about, the rest are quiet: $warnings")
    }

    @Test
    fun `each failing listener is warned about once, so a second one's first failure is not hidden`() {
        val recorder = Recorder()
        val lsd = LsdContext(listOf(Failing(), AlsoFailing(), recorder), RecordingSink())

        oneScenario(lsd)
        oneScenario(lsd, "Another")
        lsd.completeReport("Orders", "orders")

        assertTrue(recorder.events.containsAll(listOf("begun orders", "captured", "written orders")), recorder.events.toString())
        val warnings = synchronized(records) { records.filter { it.level == Level.WARNING && "(listener " in it.message } }
        assertEquals(2, warnings.size, "each failing listener is warned about once: $warnings")
        assertEquals(1, warnings.count { "(listener Failing)" in it.message }, warnings.toString())
        assertEquals(1, warnings.count { "(listener AlsoFailing)" in it.message }, warnings.toString())
    }

    @Test
    fun `the shutdown hook is registered while any listener has one`() {
        val none = Recorder()
        val some = Recorder().also { it.hook = true }
        assertFalse(LsdContext(listOf(none), RecordingSink()).exitHookRegistered)
        assertFalse(LsdContext(emptyList(), RecordingSink()).exitHookRegistered)
        assertTrue(LsdContext(listOf(none, some), RecordingSink()).exitHookRegistered)
    }

    @Test
    fun `clearing the context tells its listeners to match their shutdown hook`() {
        val recorder = Recorder()
        val lsd = LsdContext(listOf(recorder), RecordingSink())

        lsd.clear()

        assertEquals(listOf("sync"), recorder.events)
    }

    // App mode

    @Test
    fun `an app request is titled and started, completed, and its report written at exit`() {
        appOn()
        val recorder = Recorder()
        val sink = RecordingSink()
        val lsd = LsdContext(listOf(recorder), sink)

        val request = checkNotNull(lsd.beginAppScenario("GET /orders"))
        request.bind().use { lsd.call("Browser", "Orders", "GET /orders") }
        request.complete("GET /orders")
        lsd.finishAppReport()

        val key = AppMode.REPORT_KEY
        assertEquals(
            listOf("title $key Orders app", "started $key GET /orders", "captured", "completed $key GET /orders SUCCESS", "written $key", "sync"),
            recorder.events,
        )
        val written = sink.reports.single()
        assertEquals("Orders app", written.title)
        assertEquals(listOf("GET /orders"), written.scenarioTitles)
        assertEquals(1, sink.indexes.size, "the index is written after the report")
    }

    @Test
    fun `an app run with nothing to write still tells its listeners the report is done`() {
        appOn()
        val recorder = Recorder()
        val sink = RecordingSink()
        val lsd = LsdContext(listOf(recorder), sink)

        checkNotNull(lsd.beginAppScenario("GET /orders")).discard()
        lsd.finishAppReport()

        val key = AppMode.REPORT_KEY
        assertEquals(listOf("title $key Orders app", "started $key GET /orders", "discarded", "written $key", "sync"), recorder.events)
        assertTrue(sink.reports.isEmpty(), "no report was written")
    }

    @Test
    fun `a capture made outside any request goes to a background scenario that is titled and started`() {
        appOn()
        val recorder = Recorder()
        val lsd = LsdContext(listOf(recorder), RecordingSink())

        val job = Thread { lsd.call("Job", "Database", "a background query") }
        job.start()
        job.join()

        val key = AppMode.REPORT_KEY
        assertEquals(listOf("title $key Orders app", "started $key ${IdleCaptures.TITLE}"), recorder.events.take(2))
    }

    @Test
    fun `with app mode off no request scenario is begun, so no listener hears of one`() {
        val recorder = Recorder()
        val lsd = LsdContext(listOf(recorder), RecordingSink())

        assertNull(lsd.beginAppScenario("GET /orders"))
        assertEquals(emptyList<String>(), recorder.events)
    }

    // The sink

    @Test
    fun `a report is written through the sink with its title, key, directory and scenarios`() {
        val sink = RecordingSink()
        val lsd = LsdContext(emptyList(), sink)
        oneScenario(lsd)

        val files = lsd.completeReport("Orders", "orders")

        val written = sink.reports.single()
        assertEquals("Orders", written.title)
        assertEquals("orders", written.reportKey)
        assertEquals("Orders", written.fileTitle)
        assertEquals(lsd.outputDirectory.toPath(), written.outputDir)
        assertEquals(listOf("Place an order"), written.scenarioTitles)
        assertEquals(written.outputDir.resolve("Orders.html"), files.diagramHtml)
        assertEquals(written.outputDir.resolve("Orders.json"), files.reportJson)
    }

    @Test
    fun `a report's title for its files can differ from the title it shows`() {
        val sink = RecordingSink()
        val lsd = LsdContext(emptyList(), sink)
        oneScenario(lsd)

        lsd.completeReport("Shown title", "orders", "api", "file-title")

        val written = sink.reports.single()
        assertEquals("Shown title", written.title)
        assertEquals("file-title", written.fileTitle)
    }

    @Test
    fun `the index is handed what the sink wrote, as the sink returned it, in order`() {
        val sink = RecordingSink()
        val lsd = LsdContext(emptyList(), sink)
        oneScenario(lsd, "One", "a")
        lsd.completeReport("First", "a")
        oneScenario(lsd, "Two", "b")
        lsd.completeReport("Second", "b")

        val index = lsd.createIndex()

        assertEquals(lsd.outputDirectory.toPath().resolve("fake-index.html"), index)
        val handed = sink.indexes.single()
        assertEquals(listOf("record-1", "record-2"), handed.map { it.record })
        assertEquals(listOf("First.html", "Second.html"), handed.map { it.diagramHtml.fileName.toString() })
    }

    @Test
    fun `the index of a context that wrote nothing is empty, and cleared reports are forgotten`() {
        val sink = RecordingSink()
        val lsd = LsdContext(emptyList(), sink)
        lsd.createIndex()
        oneScenario(lsd)
        lsd.completeReport("Orders", "orders")
        lsd.clear()
        lsd.createIndex()

        assertEquals(listOf(0, 0), sink.indexes.map { it.size })
    }

    @Test
    fun `a sink that fails fails the report, and no listener is told it was written`() {
        val recorder = Recorder()
        val lsd = LsdContext(listOf(recorder), RecordingSink(failWith = IOException("disk full")))
        oneScenario(lsd)

        val failure = assertThrows(IOException::class.java) { lsd.completeReport("Orders", "orders") }

        assertEquals("disk full", failure.message)
        assertFalse(recorder.events.any { it.startsWith("written") }, recorder.events.toString())
    }

    // The HTML sink

    @Test
    fun `the HTML sink writes the page, the data and an index that lists them`() {
        val lsd = LsdContext(emptyList(), HtmlReportSink())
        oneScenario(lsd)

        val files = lsd.completeReport("Orders", "orders")
        val index = lsd.createIndex()

        assertTrue(files.diagramHtml.exists(), files.toString())
        assertTrue(files.reportJson.exists(), files.toString())
        assertTrue("Place an order" in files.reportJson.readText())
        assertTrue("Orders" in index.readText(), "the index lists the report")
        assertEquals(tempDir, index.parent)
    }

    @Test
    fun `the index lists a report the context was handed even when its own entry file is gone`() {
        val lsd = LsdContext(emptyList(), HtmlReportSink())
        oneScenario(lsd)
        val files = lsd.completeReport("Orders", "orders")
        tempDir.resolve(".lsd-index").toFile().deleteRecursively()

        val index = lsd.createIndex()

        assertTrue(files.diagramHtml.fileName.toString() in index.readText(), "the index lists the report")
    }

    @Test
    fun `the HTML sink asks for its writer on each call, so the properties are read as they are now`() {
        var asked = 0
        val sink =
            HtmlReportSink {
                asked++
                reportWriter()
            }
        val lsd = LsdContext(emptyList(), sink)
        oneScenario(lsd)

        lsd.completeReport("Orders", "orders")
        lsd.createIndex()

        assertEquals(2, asked)
    }

    @Test
    fun `the HTML sink leaves out of its index what another sink wrote`() {
        val sink = HtmlReportSink()
        val foreign = WrittenReport(tempDir.resolve("foreign-report.html"), tempDir.resolve("foreign-report.json"), record = "not a report file")
        val none = WrittenReport(tempDir.resolve("bare.html"), tempDir.resolve("bare.json"))

        val index = sink.writeIndex(tempDir, listOf(foreign, none))

        assertTrue(Files.exists(index))
        assertFalse("foreign-report.html" in index.readText())
    }

    // The default wiring

    @Test
    fun `the context built without collaborators has the listeners and the sink the JVM's has`() {
        val lsd = LsdContext()
        oneScenario(lsd)

        val files = lsd.completeReport("Orders", "orders")

        assertTrue(files.diagramHtml.exists(), "it writes the HTML report")
        assertFalse(lsd.exitHookRegistered, "live capture is off without a Studio URL, so it keeps no shutdown hook")
    }
}
