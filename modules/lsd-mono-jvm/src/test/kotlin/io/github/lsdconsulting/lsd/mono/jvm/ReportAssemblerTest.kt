package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.testing.LsdTestConfig
import io.github.lsdconsulting.lsd.mono.report.model.KnownReportSource
import io.github.lsdconsulting.lsd.mono.report.model.StatusJson
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

/** [ReportAssembler] on its own (R3): what goes into a report, and what is told once it is written. */
@LsdTestConfig
class ReportAssemblerTest {
    @TempDir
    lateinit var tempDir: Path

    private val parts by lazy { ContextParts(tempDir) }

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

    private fun strayWarnings(): Int =
        synchronized(records) { records.count { it.level == Level.WARNING && it.message.contains("captured outside") } }

    @Test
    fun `an app report with nothing in it is not written`() {
        assertNull(parts.assembler.write("Shop", AppMode.REPORT_KEY, KnownReportSource.API))
        assertTrue(parts.sink.reports.isEmpty())
        assertTrue(parts.heard.isEmpty())
    }

    @Test
    fun `the default report drops stray captures, and the written report is indexed and announced`() {
        parts.scenarios.defaultScenario.addFact("stray", "1")
        val files = parts.assembler.write("Report", null, KnownReportSource.API, fileTitle = "report-file")!!
        assertEquals(tempDir.resolve("report-file.html"), files.diagramHtml)
        assertEquals(tempDir.resolve("report-file.json"), files.reportJson)
        assertTrue(parts.scenarios.defaultScenario.isEmpty())
        assertEquals(
            "Report",
            parts.sink.reports
                .single()
                .title,
        )
        assertTrue(
            parts.sink.reports
                .single()
                .scenarios
                .isEmpty(),
        )
        assertEquals(listOf("written null"), parts.heard)
        assertEquals(1, parts.reports.writtenSoFar().size)
        assertEquals(tempDir.resolve("index.html"), parts.assembler.createIndex())
    }

    @Test
    fun `a scenario still running is completed into its report as a warning, others are left`() {
        parts.scenarios.begin("r", "running", bindCurrentThread = false)
        val other = parts.scenarios.begin("other", "elsewhere", bindCurrentThread = false)
        parts.assembler.write("R", "r", "junit")
        val scenario = parts.sink.reports
            .single()
            .scenarios
            .single()
        assertEquals("running", scenario.title)
        assertEquals(StatusJson.WARN, scenario.status)
        assertTrue(parts.scenarios.isActive(other))
    }

    @Test
    fun `a keyed report drops stray captures when nothing is running, and says so`() {
        parts.scenarios.defaultScenario.addFact("stray", "1")
        parts.assembler.write("R", "r", "junit")
        assertTrue(parts.scenarios.defaultScenario.isEmpty(), "dropped")
        assertEquals(1, strayWarnings())
    }

    @Test
    fun `a keyed report keeps stray captures while another scenario is still running`() {
        val running = parts.scenarios.begin("other", "elsewhere", bindCurrentThread = false)
        parts.scenarios.defaultScenario.addFact("stray", "1")
        parts.assembler.write("R", "r", "junit")
        assertFalse(parts.scenarios.defaultScenario.isEmpty(), "kept for the running scenario to take over")
        assertEquals(0, strayWarnings())
        assertTrue(parts.scenarios.isActive(running))
    }

    @Test
    fun `report block keys are unique while open`() {
        val first = parts.assembler.open("Shop")
        val second = parts.assembler.open("Shop")
        assertEquals("Shop", first)
        assertEquals("Shop #2", second)
        parts.assembler.close(first)
        assertEquals("Shop", parts.assembler.open("Shop"))
    }
}
