package io.github.lsdconsulting.lsd.mono.jvm

import io.github.lsdconsulting.lsd.mono.jvm.domain.Scenario
import io.github.lsdconsulting.lsd.mono.jvm.report.ReportJsonMapper
import io.github.lsdconsulting.lsd.mono.jvm.report.ReportSink
import io.github.lsdconsulting.lsd.mono.jvm.report.WrittenReport
import io.github.lsdconsulting.lsd.mono.report.model.ReportJson
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The collaborators [LsdContext] is split into (R3), wired as it wires them but each built here, with a
 * sink and a listener that only take notes, so a test can drive one directly. [owner] only makes the
 * scenarios: none of the parts asks it anything. Complete or discard a scenario through [lifecycle],
 * not the scenario itself, which would go to [owner].
 */
internal class ContextParts(
    private val outputDir: Path,
    appOn: Boolean = false,
) {
    val owner = LsdContext(emptyList(), NotesSink(outputDir))
    val lock = ReportLock()
    val guard = CaptureGuard()
    val heard: MutableList<String> = CopyOnWriteArrayList()
    val listeners = ScenarioListeners(listOf(Notes(heard)), guard)
    val app =
        AppMode(
            studioUrl = { if (appOn) "ws://localhost:1/live" else null },
            enabled = { appOn },
            appName = { "Shop" },
            mainCommand = { null },
        )
    val reports = CompletedReports(lock, limit = { key -> if (key == AppMode.REPORT_KEY) app.maxScenarios else Int.MAX_VALUE })
    val scenarios = ScenarioRegistry(lock) { key, reportKey, sequence, background -> LsdScenario(owner, key, reportKey, sequence, background) }
    val participants = ScenarioParticipants(lock) { scenarios.isDefault(it) }
    val lifecycle = ScenarioLifecycle(lock, scenarios, reports, participants, listeners, TimingConfig())
    val sink = NotesSink(outputDir)
    val assembler = ReportAssembler(lock, scenarios, reports, lifecycle, app, listeners, sink, ReportJsonMapper { "id" }, outputDirectory = { outputDir })
    val run = AppRun(app, lock, scenarios, lifecycle, assembler, listeners, guard, studioUrl = { "ws://localhost:1/live" })

    /** The titles of [reportKey]'s completed scenarios, taking them. */
    fun takeTitles(reportKey: String?): List<String> = reports.take(reportKey).map { it.title }

    /** Takes notes of what it is told, as one line each. */
    class Notes(
        private val heard: MutableList<String>,
    ) : ScenarioListener {
        override fun title(
            reportKey: String?,
            title: String,
        ) {
            heard += "title $reportKey $title"
        }

        override fun begun(reportKey: String?) {
            heard += "begun $reportKey"
        }

        override fun started(
            reportKey: String?,
            scenario: Any,
            title: String,
            snapshot: (title: String) -> Scenario?,
        ) {
            heard += "started $reportKey $title"
        }

        override fun completed(
            reportKey: String?,
            stored: Scenario,
            scenario: Any?,
        ) {
            heard += "completed $reportKey ${stored.title}"
        }

        override fun discarded(scenario: Any) {
            heard += "discarded ${(scenario as LsdScenario).key}"
        }

        override fun written(reportKey: String?) {
            heard += "written $reportKey"
        }
    }

    /** Writes nothing: keeps the reports it is given. */
    class NotesSink(
        private val dir: Path,
    ) : ReportSink {
        val reports: MutableList<ReportJson> = CopyOnWriteArrayList()

        override fun writeReport(
            report: ReportJson,
            outputDir: Path,
            reportKey: String?,
            fileTitle: String,
        ): WrittenReport {
            reports += report
            return WrittenReport(dir.resolve("$fileTitle.html"), dir.resolve("$fileTitle.json"))
        }

        override fun writeIndex(
            outputDir: Path,
            written: List<WrittenReport>,
        ): Path = dir.resolve("index.html")
    }
}
